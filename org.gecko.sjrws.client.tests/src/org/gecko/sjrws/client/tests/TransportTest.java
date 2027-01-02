/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

import org.gecko.sjrws.client.transport.ClientOptions;
import org.gecko.sjrws.client.transport.ClientTransport;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.client.transport.TransportResponse;
import org.gecko.sjrws.spi.TlsOptions;
import org.gecko.sjrws.spi.TlsOptions.ClientAuthentication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

/** What every {@link ClientTransport} has to do, against the server of the JDK. */
@Timeout(30)
public class TransportTest {

	private static final char[] PASSWORD = "changeit".toCharArray();
	private static final Duration SHORT = Duration.ofMillis(700);

	@TempDir
	File folder;

	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
	/** The ports of the clients, so the number of connections is known. */
	private final Set<Integer> connections = ConcurrentHashMap.newKeySet();
	private final AtomicReference<Map<String, List<String>>> received = new AtomicReference<>();
	private final AtomicReference<String> requestedUri = new AtomicReference<>();
	private final AtomicBoolean incomplete = new AtomicBoolean();
	private final CountDownLatch entered = new CountDownLatch(1);
	private final CountDownLatch release = new CountDownLatch(1);
	/** Counts the requests which have arrived and get no response before the end of the test. */
	private final Semaphore waiting = new Semaphore(0);
	private HttpServer server;
	private ClientTransport.Connector connector;

	@BeforeEach
	void open() throws IOException {
		start(HttpServer.create());
		connect(Duration.ofSeconds(20), null, TlsOptions.defaults());
	}

	@AfterEach
	void close() {
		release.countDown();
		connector.close();
		server.stop(0);
		executor.shutdownNow();
	}

	private void start(HttpServer created) throws IOException {
		server = created;
		server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.setExecutor(executor);
		server.createContext("/", this::handle);
		server.start();
	}

	private void handle(HttpExchange exchange) throws IOException {
		connections.add(exchange.getRemoteAddress().getPort());
		received.set(new TreeMap<>(exchange.getRequestHeaders()));
		requestedUri.set(exchange.getRequestURI().toString());
		String path = exchange.getRequestURI().getPath();
		try (exchange) {
			switch (path) {
			case "/slow" -> {
				waiting.release();
				await(release);
				exchange.sendResponseHeaders(200, -1);
			}
			case "/early" -> exchange.sendResponseHeaders(413, -1);
			case "/empty" -> exchange.sendResponseHeaders(204, -1);
			case "/stream" -> {
				exchange.sendResponseHeaders(200, 0);
				exchange.getResponseBody().write('a');
				exchange.getResponseBody().flush();
				entered.countDown();
				await(release);
				exchange.getResponseBody().write('b');
			}
			case "/counted" -> {
				exchange.sendResponseHeaders(200, 0);
				byte[] block = new byte[40];
				for (int i = 0; i < 2000 * block.length; i++) {
					block[i % block.length] = (byte) (i % 101);
					if (i % block.length == block.length - 1) {
						exchange.getResponseBody().write(block);
						exchange.getResponseBody().flush();
					}
				}
			}
			case "/large" -> {
				exchange.sendResponseHeaders(200, 0);
				byte[] block = new byte[64 * 1024];
				for (int i = 0; i < 1600; i++) {
					exchange.getResponseBody().write(block);
				}
			}
			default -> {
				byte[] body;
				try {
					body = exchange.getRequestBody().readAllBytes();
				} catch (IOException e) {
					incomplete.set(true);
					throw e;
				}
				exchange.getResponseHeaders().put("X-Values", List.of("1", "2"));
				exchange.getResponseHeaders().set("X-Method", exchange.getRequestMethod());
				boolean head = exchange.getRequestMethod().equals("HEAD");
				exchange.sendResponseHeaders(200, head || body.length == 0 ? -1 : body.length);
				if (!head) {
					exchange.getResponseBody().write(body);
				}
			}
			}
		} finally {
			if (path.equals("/slow") || path.equals("/stream")) {
				entered.countDown();
			}
		}
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await(20, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static ClientTransport transport() {
		return ServiceLoader.load(ClientTransport.class).iterator().next();
	}

	private void connect(Duration readTimeout, InetSocketAddress proxy, TlsOptions tls) {
		if (connector != null) {
			connector.close();
		}
		connector = transport().connect(new ClientOptions(Duration.ofSeconds(5), readTimeout, proxy, tls, executor, Map.of()));
	}

	private URI uri(String path) {
		return URI.create((server instanceof HttpsServer ? "https" : "http") + "://localhost:" + server.getAddress().getPort() + path);
	}

	private TransportResponse send(String method, String path, InputStream body, long length) throws IOException, InterruptedException {
		return connector.send(new TransportRequest(method, uri(path), Map.of("X-Test", List.of("a", "b")), body, length));
	}

	private TransportResponse get(String path) throws IOException, InterruptedException {
		return send("GET", path, null, 0);
	}

	private static byte[] read(TransportResponse response) throws IOException {
		try (InputStream in = response.body()) {
			return in.readAllBytes();
		}
	}

	private static List<String> header(TransportResponse response, String name) {
		return response.headers().entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).findFirst().orElseThrow()
				.getValue();
	}

	private static String header(Map<String, List<String>> headers, String name) {
		return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).map(e -> String.join(",", e.getValue()))
				.findFirst().orElse(null);
	}

	@Test
	void headersAndMethods() throws Exception {
		for (String method : List.of("GET", "HEAD", "DELETE", "OPTIONS", "POST", "PUT", "PATCH", "OTHER")) {
			TransportResponse response = send(method, "/x%20y?a=%2F&b", null, 0);
			assertEquals(200, response.status());
			assertEquals(0, read(response).length);
			assertEquals(method, header(response, "x-method").get(0));
			assertEquals(List.of("1", "2"), header(response, "x-values"));
			assertEquals("a,b", header(received.get(), "x-test").replace(" ", ""));
			assertEquals("/x%20y?a=%2F&b", requestedUri.get());
			// the transport must not tell more about itself, and must not do things on its own
			for (String unwanted : List.of("Accept-Encoding", "Cookie", "Upgrade", "Expect")) {
				assertEquals(null, header(received.get(), unwanted), unwanted);
			}
		}
		assertEquals(204, get("/empty").status());
	}

	@Test
	void bodiesOfAnySize() throws Exception {
		for (int size : new int[] { 0, 1, 8191, 8192, 8193, 100_000, 3_000_000 }) {
			byte[] bytes = new byte[size];
			for (int i = 0; i < size; i++) {
				bytes[i] = (byte) (i * 31);
			}
			for (long length : new long[] { size, -1 }) {
				AtomicBoolean closed = new AtomicBoolean();
				InputStream body = new FilterInputStream(new ByteArrayInputStream(bytes)) {
					@Override
					public void close() {
						closed.set(true);
					}
				};
				assertArrayEquals(bytes, read(send("POST", "/", body, length)), () -> "size " + size + ", length " + length);
				for (int i = 0; i < 100 && !closed.get(); i++) {
					Thread.sleep(10);
				}
				assertTrue(closed.get(), "the body has to be closed");
			}
		}
	}

	@Test
	void connectionsAreUsedAgain() throws Exception {
		for (int i = 0; i < 50; i++) {
			read(send("POST", "/", new ByteArrayInputStream(new byte[100]), 100));
			read(get("/"));
			get("/empty").body().close();
		}
		assertTrue(connections.size() <= 3, () -> connections.size() + " connections");
	}

	@Test
	void parallelRequestsAreNotMixedUp() throws Exception {
		List<CompletableFuture<Void>> all = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			int seed = i;
			all.add(CompletableFuture.runAsync(() -> {
				try {
					for (int n = 0; n < 25; n++) {
						byte[] value = ("value " + seed + " " + n).getBytes(StandardCharsets.UTF_8);
						assertArrayEquals(value, read(send("POST", "/", new ByteArrayInputStream(value), value.length)));
					}
				} catch (IOException | InterruptedException e) {
					throw new IllegalStateException(e);
				}
			}, executor));
		}
		CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(20, TimeUnit.SECONDS);
	}

	/** An event stream can be silent for longer than the timeout. */
	@Test
	void readTimeoutEndsWithTheHeaders() throws Exception {
		connect(SHORT, null, TlsOptions.defaults());
		TransportResponse response = get("/stream");
		assertEquals('a', response.body().read());
		Thread.sleep(2 * SHORT.toMillis());
		release.countDown();
		assertEquals('b', response.body().read());
		assertEquals(-1, response.body().read());
		response.body().close();
	}

	@Test
	void timeoutWhileWaitingForTheResponse() throws Exception {
		connect(SHORT, null, TlsOptions.defaults());
		IOException e = assertThrows(IOException.class, () -> get("/slow"));
		assertTrue(e instanceof SocketTimeoutException || e.getClass().getSimpleName().contains("Timeout"), e::toString);
		assertEquals(200, get("/").status());
	}

	@Test
	void closingTheBodyEndsABlockedRead() throws Exception {
		TransportResponse response = get("/stream");
		assertEquals('a', response.body().read());
		CompletableFuture<Integer> read = CompletableFuture.supplyAsync(() -> {
			try {
				return response.body().read();
			} catch (IOException e) {
				return -2;
			}
		}, executor);
		Thread.sleep(200);
		response.body().close();
		assertTrue(read.get(3, TimeUnit.SECONDS) < 0);
	}

	/** An event source is closed by another thread than the one which reads, at any point of a chunk. */
	@Test
	void closingTheBodyDuringReadsIsSafe() throws Exception {
		for (int round = 0; round < 500; round++) {
			TransportResponse response = get("/counted");
			CountDownLatch started = new CountDownLatch(1);
			CompletableFuture<Void> reader = CompletableFuture.runAsync(() -> {
				byte[] buffer = new byte[64];
				int position = 0;
				try {
					for (int n = response.body().read(buffer); n >= 0; n = response.body().read(buffer)) {
						for (int i = 0; i < n; i++) {
							assertEquals(position++ % 101, buffer[i]);
						}
						started.countDown();
					}
				} catch (IOException e) {
					// closed
				} finally {
					started.countDown();
				}
			}, executor);
			started.await();
			for (int i = round * 20; i > 0; i--) {
				Thread.onSpinWait();
			}
			response.body().close();
			reader.get(5, TimeUnit.SECONDS);
		}
	}

	/** Otherwise closing would take as long as the server sends. */
	@Test
	void closingDoesNotReadTheRest() throws Exception {
		TransportResponse response = get("/stream");
		long start = System.nanoTime();
		response.body().close();
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
		assertEquals(200, get("/").status());
	}

	/** The response is larger than all buffers together, and must not be collected in memory. */
	@Test
	void largeResponsesAreNotBuffered() throws Exception {
		TransportResponse response = get("/large");
		Thread.sleep(500);
		System.gc();
		long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
		assertTrue(used < 90L * 1024 * 1024, () -> used + " bytes");
		long count = 0;
		byte[] buffer = new byte[10_000];
		for (int n = response.body().read(buffer); n >= 0; n = response.body().read(buffer)) {
			count += n;
		}
		response.body().close();
		assertEquals(1600L * 64 * 1024, count);
	}

	@Test
	void interruptCancelsTheRequest() throws Exception {
		for (boolean virtual : new boolean[] { true, false }) {
			AtomicReference<Throwable> result = new AtomicReference<>();
			Runnable task = () -> {
				try {
					get("/slow");
				} catch (IOException | InterruptedException e) {
					result.set(e);
				}
			};
			Thread thread = virtual ? Thread.ofVirtual().start(task) : Thread.ofPlatform().start(task);
			Thread.sleep(300);
			thread.interrupt();
			thread.join(3000);
			assertTrue(result.get() instanceof InterruptedException, () -> virtual + ": " + result.get());
		}
	}

	/** An entity which does not come: reading it waits until it is closed or the reader is interrupted. */
	private static final class Stalled extends InputStream {

		final CountDownLatch reading = new CountDownLatch(1);
		final CountDownLatch closed = new CountDownLatch(1);

		@Override
		public int read() throws IOException {
			reading.countDown();
			try {
				if (!closed.await(20, TimeUnit.SECONDS)) {
					throw new IOException("Nobody closed the entity");
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new InterruptedIOException();
			}
			throw new IOException("Closed");
		}

		@Override
		public void close() {
			closed.countDown();
		}
	}

	/** @return what the request ended with, {@code null} if it has not ended */
	private Throwable interrupted(boolean virtual, InputStream body, Callable<Boolean> waits) throws Exception {
		AtomicReference<Throwable> result = new AtomicReference<>();
		Runnable task = () -> {
			try {
				send("POST", "/slow", body, -1);
			} catch (IOException | InterruptedException e) {
				result.set(e);
			}
		};
		Thread thread = virtual ? Thread.ofVirtual().start(task) : Thread.ofPlatform().start(task);
		assertTrue(waits.call(), "the request did not get as far as it should");
		thread.interrupt();
		thread.join(5000);
		return result.get();
	}

	/** Not only the wait for the response ends, also the ones before it, for every kind of thread. */
	@Test
	void interruptWhileTheEntityIsSent() throws Exception {
		for (boolean virtual : new boolean[] { true, false }) {
			Stalled stalled = new Stalled();
			Throwable result = interrupted(virtual, stalled, () -> stalled.reading.await(10, TimeUnit.SECONDS));
			assertTrue(result instanceof InterruptedException, () -> "the entity does not come, " + virtual + ": " + result);
			// the server does not read, so at some point nothing more can be sent
			InputStream endless = new InputStream() {

				@Override
				public int read() {
					return 1;
				}
			};
			Throwable second = interrupted(virtual, endless, () -> waiting.tryAcquire(10, TimeUnit.SECONDS));
			assertTrue(second instanceof InterruptedException, () -> "the server does not read, " + virtual + ": " + second);
		}
		assertEquals(200, get("/").status());
	}

	/**
	 * The reader of the entity may notice the interrupt before the transport does, and reports it its own way.
	 * The caller still has to learn that it was interrupted, not that the connection has failed.
	 */
	@Test
	void interruptNoticedByTheReaderOfTheEntity() throws Exception {
		for (boolean virtual : new boolean[] { true, false }) {
			AtomicReference<Thread> caller = new AtomicReference<>();
			InputStream body = new InputStream() {

				@Override
				public int read() throws IOException {
					if (Thread.currentThread() != caller.get()) {
						throw new IOException("Not read by the caller");
					}
					Thread.currentThread().interrupt();
					throw new InterruptedIOException();
				}
			};
			AtomicReference<Throwable> result = new AtomicReference<>();
			Runnable task = () -> {
				caller.set(Thread.currentThread());
				try {
					// with a connection which exists, more of the request is sent by the caller itself
					get("/");
					send("POST", "/slow", body, -1);
				} catch (IOException | InterruptedException e) {
					result.set(e);
				}
			};
			Thread thread = virtual ? Thread.ofVirtual().start(task) : Thread.ofPlatform().start(task);
			thread.join(10_000);
			Throwable ended = result.get();
			assumeTrue(ended == null || !"Not read by the caller".equals(String.valueOf(rootMessage(ended))),
					"This transport reads the entity with another thread");
			assertTrue(ended instanceof InterruptedException, () -> "interrupted in the entity, " + virtual + ": " + ended);
		}
		assertEquals(200, get("/").status());
	}

	private static String rootMessage(Throwable failure) {
		Throwable root = failure;
		while (root.getCause() != null) {
			root = root.getCause();
		}
		return root.getMessage();
	}

	/** The time also runs while the client waits for the entity it has to send, where another thread can end that wait. */
	@Test
	void timeoutWhileTheEntityDoesNotCome() throws Exception {
		assumeTrue(Set.of("apache", "jetty").contains(transport().name()), "The other transports read the entity with the "
				+ "thread of the caller, which cannot watch the time then");
		connect(SHORT, null, TlsOptions.defaults());
		Stalled stalled = new Stalled();
		long start = System.nanoTime();
		IOException e = assertThrows(IOException.class, () -> send("POST", "/", stalled, -1));
		assertTrue(e instanceof SocketTimeoutException || e.getClass().getSimpleName().contains("Timeout"), e::toString);
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "the timeout came too late");
		assertTrue(stalled.closed.await(10, TimeUnit.SECONDS), "the entity has to be closed");
		assertEquals(200, get("/").status());
	}

	/**
	 * A transport without threads of its own lets the caller do the exchange: it waits for the response
	 * anyway, and every other thread would have to be started and woken for each call.
	 */
	@Test
	void transportWithoutThreadsUsesTheCaller() throws Exception {
		assumeTrue(transport().name().equals("apache"), "The other transports have threads which do the exchange for all callers");
		for (boolean virtual : new boolean[] { true, false }) {
			AtomicReference<Thread> reader = new AtomicReference<>();
			AtomicReference<Throwable> failure = new AtomicReference<>();
			// not one in memory, which is taken as a whole without a read
			InputStream body = new FilterInputStream(new ByteArrayInputStream(new byte[100])) {

				@Override
				public int read(byte[] bytes, int offset, int length) throws IOException {
					reader.set(Thread.currentThread());
					return super.read(bytes, offset, length);
				}
			};
			Runnable task = () -> {
				try {
					assertEquals(100, read(send("POST", "/", body, 100)).length);
				} catch (IOException | InterruptedException | RuntimeException | AssertionError e) {
					failure.set(e);
				}
			};
			Thread thread = virtual ? Thread.ofVirtual().start(task) : Thread.ofPlatform().start(task);
			thread.join(10_000);
			assertEquals(null, failure.get());
			assertSame(thread, reader.get(), "virtual: " + virtual);
		}
	}

	/** The server must not take the part it got for the whole. */
	@Test
	void failingBodyAbortsTheRequest() throws Exception {
		for (long length : new long[] { 100_000, -1 }) {
			incomplete.set(false);
			InputStream broken = new InputStream() {

				private int rest = 50_000;

				@Override
				public int read() throws IOException {
					if (rest-- <= 0) {
						throw new IOException("Broken on purpose");
					}
					return 1;
				}
			};
			assertThrows(IOException.class, () -> send("POST", "/", broken, length));
			for (int i = 0; i < 100 && !incomplete.get(); i++) {
				Thread.sleep(20);
			}
			assertTrue(incomplete.get(), "length " + length);
		}
	}

	/** A small body with a length is sent with that length, whatever way a transport takes for it. */
	@Test
	void smallBodyIsSentWithItsLength() throws Exception {
		assertArrayEquals(new byte[1000], read(send("POST", "/", new ByteArrayInputStream(new byte[1000]), 1000)));
		assertEquals("1000", header(received.get(), "Content-Length"));
		assertEquals(null, header(received.get(), "Transfer-Encoding"));
		assumeTrue(transport().name().equals("jdk"), "Only this transport reads a small body before it sends anything, "
				+ "so only there a body with another length could be sent as if it were complete");
		assertThrows(IOException.class, () -> send("POST", "/", new ByteArrayInputStream(new byte[500]), 1000));
		assertThrows(IOException.class, () -> send("POST", "/", new ByteArrayInputStream(new byte[1000]), 500));
		assertArrayEquals(new byte[10], read(send("POST", "/", new ByteArrayInputStream(new byte[10]), 10)));
	}

	/**
	 * An entity which is in memory is taken as a whole, whatever its size: reading it in pieces copies
	 * it, and some transports need a task or a wait for each piece.
	 */
	@Test
	void entityInMemoryIsNotReadInPieces() throws Exception {
		byte[] bytes = new byte[300_000];
		for (int i = 0; i < bytes.length; i++) {
			bytes[i] = (byte) (i * 31);
		}
		AtomicInteger pieces = new AtomicInteger();
		InputStream body = new ByteArrayInputStream(bytes) {
			@Override
			public synchronized int read() {
				pieces.incrementAndGet();
				return super.read();
			}

			@Override
			public synchronized int read(byte[] target, int offset, int length) {
				pieces.incrementAndGet();
				return super.read(target, offset, length);
			}
		};
		assertArrayEquals(bytes, read(send("POST", "/", body, bytes.length)));
		assertEquals("300000", header(received.get(), "Content-Length"));
		assertEquals(null, header(received.get(), "Transfer-Encoding"));
		assertEquals(0, pieces.get());
	}

	@Test
	void unusedConnectionClosedByTheServer() throws Exception {
		read(get("/"));
		int port = server.getAddress().getPort();
		server.stop(0);
		server = HttpServer.create();
		server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
		server.setExecutor(executor);
		server.createContext("/", this::handle);
		server.start();
		assertEquals(200, get("/").status());
	}

	@Test
	void unreachableServer() throws Exception {
		int port;
		try (ServerSocket socket = new ServerSocket(0)) {
			port = socket.getLocalPort();
		}
		assertThrows(IOException.class, () -> connector
				.send(new TransportRequest("GET", URI.create("http://localhost:" + port + "/"), Map.of(), null, 0)));
		assertThrows(IOException.class, () -> connector
				.send(new TransportRequest("GET", URI.create("http://does-not-exist.invalid/"), Map.of(), null, 0)));
	}

	@Test
	void closeEndsRequestsAndThreads() throws Exception {
		connector.close();
		Set<Thread> before = new HashSet<>(Thread.getAllStackTraces().keySet());
		for (int i = 0; i < 3; i++) {
			connect(Duration.ofSeconds(20), null, TlsOptions.defaults());
			read(get("/"));
			CompletableFuture<Boolean> running = CompletableFuture.supplyAsync(() -> {
				try {
					get("/slow");
					return false;
				} catch (IOException e) {
					return true;
				} catch (InterruptedException e) {
					return false;
				}
			}, executor);
			Thread.sleep(200);
			connector.close();
			assertTrue(running.get(3, TimeUnit.SECONDS));
			assertThrows(IOException.class, () -> get("/"));
		}
		assertEquals(List.of(), SjrwsThreads.left("sjrws-client"));
		Set<Thread> left = Set.of();
		for (int i = 0; i < 100; i++) {
			left = new HashSet<>(Thread.getAllStackTraces().keySet());
			left.removeAll(before);
			// shared by the whole virtual machine
			left.removeIf(t -> !t.isAlive() || t.getName().matches(
					"(ForkJoinPool|VirtualThread|Cleaner|Common-Cleaner|Read-Poller|Write-Poller|globalEventExecutor|idle-timeout|HTTP-Dispatcher).*"));
			if (left.isEmpty()) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("Still running: " + left);
	}

	/** A platform thread which waits for a socket is not woken by everything that wakes a virtual one. */
	@Test
	void closeEndsTheRequestOfAPlatformThread() throws Exception {
		AtomicReference<Throwable> result = new AtomicReference<>();
		Thread thread = Thread.ofPlatform().start(() -> {
			try {
				get("/slow");
			} catch (IOException | InterruptedException e) {
				result.set(e);
			}
		});
		assertTrue(waiting.tryAcquire(10, TimeUnit.SECONDS), "the request did not arrive");
		connector.close();
		thread.join(5000);
		assertTrue(result.get() instanceof IOException, () -> String.valueOf(result.get()));
	}

	/** A proxy gets the whole address. The server of the JDK accepts it like a path. */
	@Test
	void proxy() throws Exception {
		connect(Duration.ofSeconds(10), server.getAddress(), TlsOptions.defaults());
		TransportResponse response = connector.send(
				new TransportRequest("GET", URI.create("http://example.invalid/hello?a=b"), Map.of(), null, 0));
		assertEquals(200, response.status());
		read(response);
		assertEquals("http://example.invalid/hello?a=b", requestedUri.get());
		assertEquals("example.invalid", header(received.get(), "Host"));
	}

	private File keyStore(String name, String host) throws Exception {
		File file = new File(folder, name + ".p12");
		Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/keytool").getPath(), "-genkeypair",
				"-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=" + name, "-ext", "SAN=dns:" + host,
				"-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(PASSWORD)).redirectErrorStream(true)
						.start();
		process.getInputStream().readAllBytes();
		assertEquals(0, process.waitFor());
		return file;
	}

	private static KeyStore load(File file) throws Exception {
		KeyStore store = KeyStore.getInstance("PKCS12");
		try (InputStream in = new FileInputStream(file)) {
			store.load(in, PASSWORD);
		}
		return store;
	}

	private static KeyStore trust(File file) throws Exception {
		KeyStore source = load(file);
		KeyStore result = KeyStore.getInstance("PKCS12");
		result.load(null, null);
		String alias = source.aliases().nextElement();
		result.setCertificateEntry(alias, source.getCertificate(alias));
		return result;
	}

	private void startTls(File keys, KeyStore trusted) throws Exception {
		server.stop(0);
		SSLContext context = TlsOptions.context(load(keys), PASSWORD, trusted);
		HttpsServer https = HttpsServer.create();
		https.setHttpsConfigurator(new HttpsConfigurator(context) {

			@Override
			public void configure(HttpsParameters parameters) {
				SSLParameters ssl = context.getDefaultSSLParameters();
				ssl.setNeedClientAuth(trusted != null);
				parameters.setSSLParameters(ssl);
			}
		});
		start(https);
	}

	private void connectTls(KeyStore keys, KeyStore trusted) throws Exception {
		connect(Duration.ofSeconds(10), null, new TlsOptions(TlsOptions.context(keys, PASSWORD, trusted), ClientAuthentication.NONE));
	}

	@Test
	void certificatesAreChecked() throws Exception {
		File good = keyStore("good", "localhost");
		startTls(good, null);
		assertThrows(IOException.class, () -> get("/"), "must not trust an unknown certificate");
		connectTls(null, trust(good));
		byte[] body = new byte[100_000];
		assertArrayEquals(body, read(send("POST", "/", new ByteArrayInputStream(body), body.length)));
		File other = keyStore("other", "example.com");
		startTls(other, null);
		connectTls(null, trust(other));
		assertThrows(IOException.class, () -> get("/"), "must check the name");
	}

	/** The secure connection is another layer above the socket, and an interrupt has to get through it. */
	@Test
	void interruptCancelsTheRequestOverTls() throws Exception {
		File good = keyStore("good", "localhost");
		startTls(good, null);
		connectTls(null, trust(good));
		assertEquals(200, get("/").status());
		for (boolean virtual : new boolean[] { true, false }) {
			Throwable result = interrupted(virtual, null, () -> waiting.tryAcquire(10, TimeUnit.SECONDS));
			assertTrue(result instanceof InterruptedException, () -> virtual + ": " + result);
		}
		assertEquals(200, get("/").status());
	}

	@Test
	void clientCertificate() throws Exception {
		File good = keyStore("good", "localhost");
		File user = keyStore("user", "user");
		startTls(good, trust(user));
		connectTls(null, trust(good));
		assertThrows(IOException.class, () -> get("/"));
		connectTls(load(user), trust(good));
		assertEquals(200, get("/").status());
	}

	/**
	 * Many clients which use TLS for the first time at the same moment. Whatever a transport sets up
	 * only once for all of them must be ready for each (Jersey issues 5749, 5359, 4566).
	 */
	@Test
	void firstSecureRequestsOfManyClientsAtOnce() throws Exception {
		File good = keyStore("good", "localhost");
		startTls(good, null);
		KeyStore trusted = trust(good);
		CountDownLatch start = new CountDownLatch(1);
		List<ClientTransport.Connector> connectors = new CopyOnWriteArrayList<>();
		List<Future<Integer>> results = new ArrayList<>();
		try {
			for (int i = 0; i < 16; i++) {
				results.add(executor.submit(() -> {
					start.await();
					TlsOptions tls = new TlsOptions(TlsOptions.context(null, PASSWORD, trusted), ClientAuthentication.NONE);
					ClientTransport.Connector own = transport()
							.connect(new ClientOptions(Duration.ofSeconds(5), Duration.ofSeconds(10), null, tls, executor, Map.of()));
					connectors.add(own);
					TransportResponse response = own.send(new TransportRequest("GET", uri("/"), Map.of(), null, 0));
					read(response);
					return response.status();
				}));
			}
			start.countDown();
			for (Future<Integer> result : results) {
				assertEquals(200, result.get(20, TimeUnit.SECONDS));
			}
		} finally {
			connectors.forEach(ClientTransport.Connector::close);
		}
	}
}
