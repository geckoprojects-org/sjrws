/*
 * Copyright (c) 2027 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.sse.SseEventSource;

/**
 * Load by a client of the Jakarta REST API: name of the output, address, platform or virtual, callers, seconds per case.
 * Which client it is, the class path decides, and for SJRWS the property perf.transport. The property perf.cases is a
 * regular expression for the names of the cases. All callers share one client and
 * call again as soon as they have read the response completely. The processor time is that of this process.
 */
public class ClientLoad {
	private static final int EVENTS = 100;
	private static final byte[] BODY = new byte[200 * 1024];
	private static final OperatingSystemMXBean SYSTEM = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
	private static final ThreadMXBean THREADS = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);

	private final Map<String, Integer> failures = new ConcurrentHashMap<>();
	private final String prefix;
	private final WebTarget target;
	private final boolean virtual;
	private final int callers;
	private final int seconds;

	private interface Call {
		void run() throws IOException, InterruptedException;
	}

	private ClientLoad(String prefix, WebTarget target, boolean virtual, int callers, int seconds) {
		this.prefix = prefix;
		this.target = target;
		this.virtual = virtual;
		this.callers = callers;
		this.seconds = seconds;
	}

	public static void main(String[] args) throws InterruptedException, IOException {
		ClientBuilder builder = ClientBuilder.newBuilder();
		String transport = System.getProperty("perf.transport");
		if (transport != null) {
			builder.property("sjrws.client.transport", transport);
		}
		Client client = builder.build();
		ClientLoad load = new ClientLoad(args[0] + " | " + args[2] + " | " + args[3], client.target(args[1]).path("perf"),
				args[2].equals("virtual"), Integer.parseInt(args[3]), Integer.parseInt(args[4]));
		load.measure("small response", load::small);
		load.measure("request of 200 KB", load::upload);
		load.measure("response of 1 MB", load::large);
		load.measure("stream of 100 events", load::stream);
		load.measure("SseEventSource, 100 events", load::events);
		client.close();
		String rss = Files.readAllLines(Path.of("/proc/self/status")).stream().filter(line -> line.startsWith("VmRSS")).findFirst()
				.orElse("").replaceAll("\\D", "");
		System.out.println(load.prefix + " | end | rssKB=" + rss + " threadsAfterClose=" + THREADS.getThreadCount() + " peak="
				+ THREADS.getPeakThreadCount() + " classes=" + ManagementFactory.getClassLoadingMXBean().getLoadedClassCount());
		System.exit(0);
	}

	private void measure(String name, Call call) throws InterruptedException {
		if (!name.matches(System.getProperty("perf.cases", ".*"))) {
			return;
		}
		run(call, Math.max(1, seconds / 2)); // warm up
		failures.clear();
		long cpu = SYSTEM.getProcessCpuTime();
		long allocated = THREADS.getTotalThreadAllocatedBytes();
		long start = System.nanoTime();
		long[] times = run(call, seconds);
		double duration = (System.nanoTime() - start) / 1e9;
		cpu = SYSTEM.getProcessCpuTime() - cpu;
		allocated = THREADS.getTotalThreadAllocatedBytes() - allocated;
		int count = Math.max(1, times.length);
		System.out.printf(Locale.ROOT, "%s | %s | %.0f calls/s, cpu %.1f us/call, allocated %.1f KB/call, p50 %.2f ms, p99 %.2f ms, threads %d, errors: %d %s%n",
				prefix, name, times.length / duration, cpu / 1e3 / count, allocated / 1024.0 / count, quantile(times, 0.5),
				quantile(times, 0.99), THREADS.getThreadCount(), failures.values().stream().mapToInt(Integer::intValue).sum(),
				failures.isEmpty() ? "" : failures);
	}

	/** Returns the sorted durations of all successful calls. */
	private long[] run(Call call, int duration) throws InterruptedException {
		long end = System.nanoTime() + duration * 1_000_000_000L;
		List<Thread> threads = new ArrayList<>();
		List<long[]> samples = new ArrayList<>();
		for (int i = 0; i < callers; i++) {
			Runnable caller = () -> {
				long[] times = repeat(call, end);
				synchronized (samples) {
					samples.add(times);
				}
			};
			threads.add(virtual ? Thread.ofVirtual().start(caller) : Thread.ofPlatform().start(caller));
		}
		for (Thread thread : threads) {
			thread.join();
		}
		return samples.stream().flatMapToLong(Arrays::stream).sorted().toArray();
	}

	private long[] repeat(Call call, long end) {
		long[] times = new long[1024];
		int count = 0;
		while (System.nanoTime() < end) {
			long start = System.nanoTime();
			try {
				call.run();
				if (count == times.length) {
					times = Arrays.copyOf(times, count * 2);
				}
				times[count++] = System.nanoTime() - start;
			} catch (IOException | RuntimeException e) {
				Throwable cause = e;
				while (cause.getCause() != null) {
					cause = cause.getCause();
				}
				failures.merge(cause.toString(), 1, Integer::sum);
			} catch (InterruptedException e) {
				break;
			}
		}
		return Arrays.copyOf(times, count);
	}

	private void small() throws IOException {
		expect("Hello x 1", target.path("hello/x").queryParam("q", 1).request().get(String.class));
	}

	private void upload() throws IOException {
		expect("204800", target.path("upload").request().post(Entity.entity(BODY, "application/octet-stream"), String.class));
	}

	private void large() throws IOException {
		try (Response response = target.path("large").queryParam("kb", 1024).request().get();
				InputStream in = response.readEntity(InputStream.class)) {
			byte[] block = new byte[8192];
			long size = 0;
			for (int n = in.read(block); n >= 0; n = in.read(block)) {
				size += n;
			}
			expect("1048576", Long.toString(size));
		}
	}

	/** Only the transport: the stream is read to its end, but not split into events. */
	private void stream() throws IOException {
		try (Response response = target.path("events").queryParam("count", EVENTS).request("text/event-stream").get();
				InputStream in = response.readEntity(InputStream.class)) {
			String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			expect("event " + (EVENTS - 1), text.substring(text.lastIndexOf("event ")).strip());
		}
	}

	/** With the API. The source is closed after the last event, otherwise it would connect again. */
	private void events() throws IOException, InterruptedException {
		CountDownLatch missing = new CountDownLatch(EVENTS);
		AtomicReference<Throwable> error = new AtomicReference<>();
		try (SseEventSource source = SseEventSource.target(target.path("events").queryParam("count", EVENTS)).build()) {
			source.register(event -> missing.countDown(), error::set);
			source.open();
			if (!missing.await(30, TimeUnit.SECONDS)) {
				throw new IOException(missing.getCount() + " events are missing", error.get());
			}
		}
	}

	private static void expect(String expected, String actual) throws IOException {
		if (!expected.equals(actual)) {
			throw new IOException("expected " + expected + " but got " + actual);
		}
	}

	private static double quantile(long[] sorted, double quantile) {
		return sorted.length == 0 ? 0 : sorted[(int) ((sorted.length - 1) * quantile)] / 1e6;
	}
}
