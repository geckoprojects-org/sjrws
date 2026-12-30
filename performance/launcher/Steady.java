/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Version;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Little load for days: seconds, seconds between two reports, then name=port of every server. Each server gets a few
 * requests per second, some event streams which stay open for ten minutes, and changes of services. Every error is
 * reported with its time, and the state of the servers regularly.
 */
public class Steady {
	private static final int STREAMS = 4;
	private static final int EVENTS = 600;

	private final HttpClient client = HttpClient.newBuilder().version(Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10)).build();
	private final String name;
	private final String base;
	private final long end;
	private final AtomicLong requests = new AtomicLong();
	private final AtomicLong events = new AtomicLong();
	private final AtomicLong complete = new AtomicLong();
	private final AtomicLong errors = new AtomicLong();
	private final AtomicLongArray lastEvent = new AtomicLongArray(STREAMS);

	private Steady(String server, long end) {
		this.name = server.substring(0, server.indexOf('='));
		this.base = "http://127.0.0.1:" + server.substring(server.indexOf('=') + 1);
		this.end = end;
	}

	public static void main(String[] args) throws InterruptedException {
		long end = System.nanoTime() + Long.parseLong(args[0]) * 1_000_000_000L;
		long interval = Long.parseLong(args[1]) * 1000;
		for (int i = 2; i < args.length; i++) {
			new Steady(args[i], end).start(interval);
		}
		while (System.nanoTime() < end) {
			Thread.sleep(1000);
		}
		log("finished");
		System.exit(0);
	}

	private void start(long interval) {
		repeat(250, () -> expect("Hello x 1", get("/perf/hello/x?q=1")));
		repeat(10_000, () -> expect("204800", text(request("/perf/upload").POST(BodyPublishers.ofByteArray(new byte[204_800])))));
		repeat(10_000, () -> expect("1048576", Integer.toString(get("/perf/large?kb=1024").length())));
		for (int i = 0; i < STREAMS; i++) {
			int number = i;
			repeat(1000, () -> stream(number));
		}
		// once at the beginning, and then after every interval; the changes run between two reports
		repeat(interval, () -> {
			report();
			get("/perf/churn?rounds=1&base=" + base);
		});
	}

	private interface Action {
		void run() throws IOException, InterruptedException;
	}

	private void repeat(long pause, Action action) {
		Thread.ofVirtual().start(() -> {
			while (System.nanoTime() < end) {
				try {
					action.run();
				} catch (IOException | RuntimeException e) {
					long count = errors.incrementAndGet();
					if (count <= 1000 || count % 1000 == 0) { // the log must stay small
						log(name + " ERROR " + count + " " + e);
					}
				} catch (InterruptedException e) {
					return;
				}
				try {
					Thread.sleep(pause);
				} catch (InterruptedException e) {
					return;
				}
			}
		});
	}

	private void stream(int number) throws IOException, InterruptedException {
		lastEvent.set(number, System.nanoTime());
		HttpResponse<InputStream> response = client.send(HttpRequest.newBuilder(URI.create(base + "/perf/events?pause=1000&count=" + EVENTS)).build(),
				BodyHandlers.ofInputStream());
		int count = 0;
		try (BufferedReader lines = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
			for (String line = lines.readLine(); line != null; line = lines.readLine()) {
				if (line.startsWith("data")) {
					expect("event " + count++, line.substring(line.indexOf(':') + 1).trim());
					events.incrementAndGet();
					lastEvent.set(number, System.nanoTime());
				}
			}
		}
		if (count != EVENTS) {
			throw new IOException("stream ended after " + count + " events, status " + response.statusCode());
		}
		complete.incrementAndGet();
	}

	private void report() throws IOException, InterruptedException {
		long silence = 0;
		for (int i = 0; i < STREAMS; i++) {
			long last = lastEvent.get(i);
			silence = last == 0 ? silence : Math.max(silence, (System.nanoTime() - last) / 1_000_000_000L);
		}
		log(name + " requests=" + requests + " events=" + events + " streams=" + complete + " errors=" + errors + " silentSeconds=" + silence
				+ " " + get("/perf/stats?gc=true"));
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30));
	}

	private String get(String path) throws IOException, InterruptedException {
		return text(request(path));
	}

	private String text(HttpRequest.Builder request) throws IOException, InterruptedException {
		HttpResponse<String> response = client.send(request.build(), BodyHandlers.ofString(StandardCharsets.ISO_8859_1));
		if (response.statusCode() != 200) {
			throw new IOException("status " + response.statusCode() + " for " + response.uri().getPath() + ": " + response.body());
		}
		requests.incrementAndGet();
		return response.body();
	}

	private static void expect(String expected, String actual) throws IOException {
		if (!expected.equals(actual)) {
			throw new IOException("expected " + expected + " but got " + actual);
		}
	}

	private static void log(String text) {
		System.out.println(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + text);
	}
}
