/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Arrays;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/** Load with keep-alive connections: port path connections seconds [size of the request body in KB, then it is a POST]. */
public class Load {
	private static final int MAX_SAMPLES = 1 << 20;

	private final int port;
	private final byte[] request;
	private final long end;
	private final LongAdder ok = new LongAdder();
	private final LongAdder busy = new LongAdder();
	private final LongAdder failed = new LongAdder();
	private final Map<String, LongAdder> failures = new ConcurrentHashMap<>();
	private final LongAccumulator slowest = new LongAccumulator(Math::max, 0);
	private final Queue<long[]> samples = new ConcurrentLinkedQueue<>();

	private Load(int port, String path, int seconds, int bodyKb) {
		this.port = port;
		byte[] head = ((bodyKb > 0 ? "POST " : "GET ") + path + " HTTP/1.1\r\nHost: localhost\r\nAccept: */*\r\n"
				+ (bodyKb > 0 ? "Content-Type: application/octet-stream\r\nContent-Length: " + bodyKb * 1024 + "\r\n" : "")
				+ "\r\n").getBytes();
		this.request = Arrays.copyOf(head, head.length + bodyKb * 1024);
		this.end = System.nanoTime() + seconds * 1_000_000_000L;
	}

	public static void main(String[] args) {
		int connections = Integer.parseInt(args[2]);
		int seconds = Integer.parseInt(args[3]);
		Load load = new Load(Integer.parseInt(args[0]), args[1], seconds, args.length > 4 ? Integer.parseInt(args[4]) : 0);
		try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int i = 0; i < connections; i++) {
				threads.execute(load::run);
			}
		}
		long[] sorted = load.samples.stream().flatMapToLong(Arrays::stream).sorted().toArray();
		System.out.printf("%s, %d connections: %d requests/s, p50 %.1f ms, p99 %.1f ms, slowest %.1f ms, 503: %d, errors: %d %s%n",
				args[1], connections, load.ok.sum() / seconds, quantile(sorted, 0.5), quantile(sorted, 0.99), load.slowest.get() / 1e6,
				load.busy.sum(), load.failed.sum(), load.failures.isEmpty() ? "" : load.failures);
	}

	private void run() {
		long[] times = new long[4096];
		int count = 0;
		while (System.nanoTime() < end) {
			try (Socket socket = new Socket()) {
				socket.setTcpNoDelay(true);
				socket.setSoTimeout(10_000);
				socket.connect(new InetSocketAddress("localhost", port), 5000);
				InputStream in = new BufferedInputStream(socket.getInputStream());
				OutputStream out = socket.getOutputStream();
				boolean open = true;
				while (open && System.nanoTime() < end) {
					long start = System.nanoTime();
					out.write(request);
					String status = line(in).substring(9, 12);
					open = skip(in);
					slowest.accumulate(System.nanoTime() - start);
					switch (status) {
					case "200" -> {
						ok.increment();
						if (count == times.length && count < MAX_SAMPLES) {
							times = Arrays.copyOf(times, count * 2);
						}
						if (count < MAX_SAMPLES) {
							times[count++] = System.nanoTime() - start;
						}
					}
					case "503" -> busy.increment();
					default -> failed(status);
					}
				}
			} catch (IOException e) {
				failed(e.getClass().getSimpleName());
			}
		}
		samples.add(Arrays.copyOf(times, count));
	}

	private void failed(String kind) {
		failed.increment();
		failures.computeIfAbsent(kind, k -> new LongAdder()).increment();
	}

	/** Reads headers and body, returns whether the connection stays open. */
	private static boolean skip(InputStream in) throws IOException {
		int length = 0;
		boolean chunked = false;
		boolean open = true;
		for (String header = line(in).toLowerCase(); !header.isEmpty(); header = line(in).toLowerCase()) {
			if (header.startsWith("content-length:")) {
				length = Integer.parseInt(header.substring(15).trim());
			}
			chunked |= header.startsWith("transfer-encoding:");
			open &= !header.equals("connection: close");
		}
		if (!chunked) {
			in.skipNBytes(length);
			return open;
		}
		int size;
		do {
			size = Integer.parseInt(line(in).trim(), 16);
			in.skipNBytes(size);
			line(in);
		} while (size > 0);
		return open;
	}

	private static String line(InputStream in) throws IOException {
		StringBuilder line = new StringBuilder();
		for (int c = in.read(); c != '\n'; c = in.read()) {
			if (c < 0) {
				throw new EOFException();
			}
			if (c != '\r') {
				line.append((char) c);
			}
		}
		return line.toString();
	}

	private static double quantile(long[] sorted, double quantile) {
		return sorted.length == 0 ? -1 : sorted[(int) (sorted.length * quantile)] / 1e6;
	}
}
