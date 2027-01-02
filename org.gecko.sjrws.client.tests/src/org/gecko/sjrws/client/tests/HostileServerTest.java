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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.gecko.sjrws.client.ClientImpl;
import org.gecko.sjrws.client.Connections;
import org.gecko.sjrws.client.ExtensionSet;
import org.gecko.sjrws.client.transport.ClientTransport;
import org.gecko.sjrws.common.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.sse.SseEventSource;

/**
 * The client against a server which does not keep to the rules: it stalls, never ends, or answers
 * what nobody asked for. Every transport has to pass, so the server speaks HTTP by hand.
 */
@Timeout(60)
public class HostileServerTest {

	/** What the server does with a request, the head ends with the empty line. */
	private interface Handler {
		void handle(Socket socket, String head) throws Exception;
	}

	private static final String OK = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 2\r\n\r\nok";
	private static final String REJECTED = "HTTP/1.1 413 Content Too Large\r\nConnection: close\r\nContent-Length: 3\r\n\r\nbig";

	private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
	private final List<String> heads = new CopyOnWriteArrayList<>();
	private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
	private final AtomicInteger accepted = new AtomicInteger();
	private ServerSocket server;
	private Client client;
	private volatile Handler handler = (socket, head) -> send(socket, OK);

	@BeforeEach
	void open() throws IOException {
		server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
		threads.execute(() -> {
			for (;;) {
				Socket socket;
				try {
					socket = server.accept();
				} catch (IOException e) {
					return;
				}
				sockets.add(socket);
				accepted.incrementAndGet();
				threads.execute(() -> serve(socket));
			}
		});
	}

	@AfterEach
	void close() throws IOException {
		if (client != null) {
			client.close();
		}
		server.close();
		for (Socket socket : sockets) {
			socket.close();
		}
		threads.shutdownNow();
	}

	private void serve(Socket socket) {
		try (socket) {
			for (String head = head(socket.getInputStream()); head != null; head = head(socket.getInputStream())) {
				heads.add(head);
				handler.handle(socket, head);
			}
		} catch (Exception e) {
			// the client went away
		} finally {
			sockets.remove(socket);
		}
	}

	private static String head(InputStream in) throws IOException {
		StringBuilder head = new StringBuilder();
		for (int b = in.read(); b >= 0; b = in.read()) {
			head.append((char) b);
			if (b == '\n' && head.length() >= 4 && head.charAt(head.length() - 3) == '\n') {
				return head.toString();
			}
		}
		return null;
	}

	private static void send(Socket socket, String text) throws IOException {
		socket.getOutputStream().write(text.getBytes(StandardCharsets.ISO_8859_1));
		socket.getOutputStream().flush();
	}

	/** Sends until the client closes the connection. */
	private static void flood(Socket socket) throws IOException {
		byte[] block = new byte[64 * 1024];
		OutputStream out = socket.getOutputStream();
		for (;;) {
			out.write(block);
		}
	}

	/** @return the number of bytes of the request body */
	private static long body(InputStream in, String head) throws IOException {
		String lower = head.toLowerCase(Locale.ROOT);
		int at = lower.indexOf("content-length:");
		if (at >= 0) {
			long length = Long.parseLong(lower.substring(at + 15, lower.indexOf('\r', at)).trim());
			in.skipNBytes(length);
			return length;
		}
		long total = 0;
		for (;;) {
			StringBuilder line = new StringBuilder();
			for (int b = in.read(); b != '\n'; b = in.read()) {
				if (b < 0) {
					throw new IOException("The body is not complete");
				}
				line.append((char) b);
			}
			int size = Integer.parseInt(line.toString().trim(), 16);
			in.skipNBytes(size + 2);
			if (size == 0) {
				return total;
			}
			total += size;
		}
	}

	private String base() {
		return "http://127.0.0.1:" + server.getLocalPort();
	}

	private ClientBuilder builder() {
		return ClientBuilder.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS);
	}

	private Invocation.Builder request(ClientBuilder builder) {
		client = builder.build();
		return client.target(base()).path("p").request();
	}

	private static void await(BooleanSupplier condition, String what) throws InterruptedException {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!condition.getAsBoolean()) {
			assertTrue(System.nanoTime() < end, what);
			Thread.sleep(10);
		}
	}

	/** Otherwise the application could add a request line or headers of its own (CWE-113). */
	@Test
	void methodsAndHeaderNamesAreChecked() {
		client = builder().build();
		String[][] bad = { { "GET", "X-A\r\nX-Injected", "v" }, { "GET", "X A", "v" }, { "GET", "X-A:", "v" },
				{ "GET / HTTP/1.1\r\nX-Injected: 1\r\nX-Rest:", "X-A", "v" }, { "GE T", "X-A", "v" }, { "", "X-A", "v" },
				{ "GET", "X-A", "v\u0000w" }, { "GET", "X-A", "v\u560d\u560aX-Injected: 1" } };
		for (String[] c : bad) {
			ProcessingException e = assertThrows(ProcessingException.class,
					() -> client.target(base()).path("p").request().header(c[1], c[2]).method(c[0]), String.join("|", c));
			assertFalse(e.getMessage().contains("\n"), e.getMessage());
		}
		assertEquals(List.of(), heads, "nothing of it must reach the server");
		assertEquals(200, client.target(base()).path("p").request().header("X-A", "v").method("M-SEARCH").getStatus());
		assertTrue(heads.get(0).startsWith("M-SEARCH /p HTTP/1.1\r\n"), heads.get(0));
	}

	/**
	 * The same for a header which a filter adds, after the request has been checked for the first time.
	 * With Netty in Jersey such a request never ended (Jersey issue 5836).
	 */
	@Test
	void headersOfAFilterAreChecked() throws Exception {
		String[][] bad = { { "X-A\r\nX-Injected", "v" }, { "X A", "v" }, { "X-A", "v\r\nX-Injected: 1" }, { "X-A", "v\u0000w" } };
		for (String[] c : bad) {
			ClientRequestFilter filter = context -> context.getHeaders().add(c[0], c[1]);
			Client filtered = ClientBuilder.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
					.register(filter).build();
			try {
				Invocation.Builder request = filtered.target(base()).path("p").request();
				ProcessingException e = assertThrows(ProcessingException.class, request::get, String.join("|", c));
				assertFalse(e.getMessage().contains("\n"), e.getMessage());
				ExecutionException failed = assertThrows(ExecutionException.class,
						() -> request.async().get().get(10, TimeUnit.SECONDS), String.join("|", c));
				assertTrue(failed.getCause() instanceof ProcessingException, () -> String.valueOf(failed.getCause()));
			} finally {
				filtered.close();
			}
		}
		assertEquals(List.of(), heads, "nothing of it must reach the server");
	}

	/**
	 * A server may answer and close the connection before it has read the request, for example because
	 * the entity is too large for it. That resets the connection while the client is still sending, and
	 * the failed upload must not hide the response which has arrived.
	 */
	@Test
	void responseOfAServerWhichDoesNotReadTheEntityIsDelivered() {
		String transport = ServiceLoader.load(ClientTransport.class).iterator().next().name();
		assumeFalse(Set.of("jdk", "jetty").contains(transport), "The HTTP clients of the JDK and of Jetty give up a response when "
				+ "the upload fails before they have read it, and offer no way to read it after that");
		handler = (socket, head) -> {
			socket.getInputStream().readNBytes(100_000);
			send(socket, REJECTED);
			// with unread bytes of the request, which resets the connection
			socket.close();
		};
		assertRejected();
	}

	/** The same server with better manners: it takes what the client still sends, so no client has an excuse. */
	@Test
	void responseOfAServerWhichDropsTheEntityIsDelivered() {
		handler = (socket, head) -> {
			socket.getInputStream().readNBytes(100_000);
			send(socket, REJECTED);
			socket.shutdownOutput();
			socket.getInputStream().transferTo(OutputStream.nullOutputStream());
			socket.close();
		};
		assertRejected();
	}

	private void assertRejected() {
		client = builder().build();
		// more than the buffers of the sockets take, so the client is still sending when the answer comes
		byte[] block = new byte[64 * 1024];
		StreamingOutput large = out -> {
			for (int i = 0; i < 512; i++) {
				out.write(block);
			}
		};
		for (boolean streamed : List.of(true, false)) {
			for (int i = 0; i < 20; i++) {
				Entity<?> entity = streamed ? Entity.entity(large, MediaType.APPLICATION_OCTET_STREAM)
						: Entity.entity(new byte[512 * block.length], MediaType.APPLICATION_OCTET_STREAM);
				try (Response response = client.target(base()).path("p").request().post(entity)) {
					assertEquals(413, response.getStatus());
					assertEquals("big", response.readEntity(String.class));
				}
			}
		}
	}

	/** The server reads nothing for longer than a second, so the writer of the entity is blocked for a while. */
	@Test
	void stallingServerGetsTheWholeEntity() {
		AtomicLong received = new AtomicLong(-1);
		handler = (socket, head) -> {
			Thread.sleep(1300);
			received.set(body(socket.getInputStream(), head));
			send(socket, OK);
		};
		byte[] data = new byte[8 * 1024 * 1024];
		assertEquals("ok", request(builder()).post(Entity.entity(new ByteArrayInputStream(data), "application/octet-stream"),
				String.class));
		assertEquals(data.length, received.get());
	}

	/** An executor of the application is for the asynchronous calls only, the client must not need a second thread of it. */
	@Test
	void boundedExecutorOfTheApplication() throws Exception {
		handler = (socket, head) -> {
			body(socket.getInputStream(), head.contains("POST") ? head : "content-length: 0\r");
			send(socket, OK);
		};
		ExecutorService one = Executors.newFixedThreadPool(1);
		try {
			client = builder().executorService(one).build();
			Future<String> plain = client.target(base()).request().async().get(String.class);
			assertEquals("ok", plain.get(10, TimeUnit.SECONDS));
			Future<String> streamed = client.target(base()).request().async()
					.post(Entity.entity(new ByteArrayInputStream(new byte[100_000]), "application/octet-stream"), String.class);
			assertEquals("ok", streamed.get(10, TimeUnit.SECONDS));
			client.close();
			assertFalse(one.isShutdown(), "the executor belongs to the application");
		} finally {
			one.shutdownNow();
		}
	}

	@Test
	void failedRequestClosesTheEntity() throws Exception {
		int unused;
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			unused = socket.getLocalPort();
		}
		AtomicBoolean closed = new AtomicBoolean();
		InputStream endless = new InputStream() {

			@Override
			public int read() {
				return 'x';
			}

			@Override
			public void close() {
				closed.set(true);
			}
		};
		client = builder().build();
		ProcessingException e = assertThrows(ProcessingException.class, () -> client.target("http://127.0.0.1:" + unused)
				.request().post(Entity.entity(endless, "application/octet-stream")));
		await(closed::get, "the entity has to be closed");
		// what happened and what to do, without the internals of the transport
		assertTrue(e.getMessage().contains("127.0.0.1:" + unused) && e.getMessage().contains("onnect"), e.getMessage());
		assertTrue(e.getMessage().length() < 300 && !e.getMessage().contains("\n"), e.getMessage());
		assertFalse(e.getMessage().contains("Exception"), e.getMessage());
	}

	/** The end of a connection can be noticed just when it is taken for the next request, which must not wait for ever. */
	@Test
	void connectionsWhichAreClosedWithoutNotice() {
		handler = (socket, head) -> {
			send(socket, OK);
			// at once, or while the client already sends the next request
			LockSupport.parkNanos(ThreadLocalRandom.current().nextInt(150_000));
			socket.close();
		};
		client = builder().readTimeout(5, TimeUnit.SECONDS).build();
		for (int i = 0; i < 3000; i++) {
			assertEquals("ok", client.target(base()).request().get(String.class));
		}
	}

	@Test
	void silentServerIsReportedAsTimeout() {
		handler = (socket, head) -> Thread.sleep(20_000);
		ProcessingException e = assertThrows(ProcessingException.class,
				() -> request(builder().readTimeout(300, TimeUnit.MILLISECONDS)).get());
		assertTrue(e.getMessage().contains("sjrws.client.read.timeout") && e.getMessage().contains("300"), e.getMessage());
		assertTrue(e.getMessage().length() < 300 && !e.getMessage().contains("\n"), e.getMessage());
	}

	/** The application did not ask for the body of an error, so it must not fill the memory or take for ever. */
	@Test
	void endlessBodyOfAnError() {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 500 Oops\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n");
			flood(socket);
		};
		InternalServerErrorException e = assertThrows(InternalServerErrorException.class,
				() -> request(builder()).get(String.class));
		int length = e.getResponse().readEntity(String.class).length();
		assertTrue(length > 0 && length <= 64 * 1024, () -> "kept " + length);
	}

	@Test
	void slowBodyOfAnError() {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 500 Oops\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n");
			for (;;) {
				send(socket, "a");
				Thread.sleep(50);
			}
		};
		long start = System.nanoTime();
		InternalServerErrorException e = assertThrows(InternalServerErrorException.class,
				() -> request(builder().readTimeout(400, TimeUnit.MILLISECONDS)).get(String.class));
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
		assertTrue(e.getResponse().readEntity(String.class).startsWith("aa"));
	}

	/** What the client collects in memory has a limit, what the application reads itself has none. */
	@Test
	void endlessBody() throws Exception {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n");
			flood(socket);
		};
		Invocation.Builder request = request(builder().property("sjrws.client.max.entity.size", 100_000));
		ProcessingException e = assertThrows(ProcessingException.class, () -> request.get(String.class));
		assertTrue(e.getMessage().contains("sjrws.client.max.entity.size"), e.getMessage());
		e = assertThrows(ProcessingException.class, () -> request.get(byte[].class));
		assertTrue(e.getMessage().contains("sjrws.client.max.entity.size"), e.getMessage());
		Response response = request.get();
		e = assertThrows(ProcessingException.class, response::bufferEntity);
		assertTrue(e.getMessage().contains("sjrws.client.max.entity.size"), e.getMessage());
		try (InputStream in = request.get(InputStream.class)) {
			assertEquals(300_000, in.readNBytes(300_000).length);
		}
	}

	/** Each read is in time, but the whole takes for ever. */
	@Test
	void totalTimeoutEndsADrippingBody() {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n");
			for (;;) {
				send(socket, "a");
				Thread.sleep(50);
			}
		};
		Invocation.Builder request = request(builder().property("sjrws.client.total.timeout", 500));
		long start = System.nanoTime();
		ProcessingException e = assertThrows(ProcessingException.class, () -> request.get(String.class));
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
		assertTrue(e.getMessage().contains("sjrws.client.total.timeout"), e.getMessage());
	}

	@Test
	void announcedLengthOverTheLimitIsRefusedAtOnce() {
		handler = (socket, head) -> {
			// announces more than allowed and never sends it
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 100001\r\nConnection: close\r\n\r\n");
			Thread.sleep(30_000);
		};
		Invocation.Builder request = request(builder().property("sjrws.client.max.entity.size", 100_000));
		long start = System.nanoTime();
		ProcessingException e = assertThrows(ProcessingException.class, () -> request.get(String.class));
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
		assertTrue(e.getMessage().contains("sjrws.client.max.entity.size"), e.getMessage());
	}

	@Test
	void eventStreamReadAsAStreamMayBeNearlySilent() throws Exception {
		CountDownLatch silence = new CountDownLatch(1);
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n");
			// far below every data rate, but never as silent as the read timeout
			for (int i = 0; i < 12; i++) {
				send(socket, "d\r\n: keepalive\n\n\r\n");
				Thread.sleep(100);
			}
			silence.await(30, TimeUnit.SECONDS);
		};
		Invocation.Builder request = request(builder().readTimeout(500, TimeUnit.MILLISECONDS))
				.accept(MediaType.SERVER_SENT_EVENTS);
		try (Response response = request.get(); InputStream in = response.readEntity(InputStream.class)) {
			assertEquals(12 * 13, in.readNBytes(12 * 13).length);
			// the read timeout counts between two reads, so a stream that became silent is noticed
			long start = System.nanoTime();
			assertThrows(IOException.class, in::read);
			assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
		} finally {
			silence.countDown();
		}
	}

	@Test
	void closingAStreamFromAnotherThreadEndsTheRead() throws Exception {
		CountDownLatch end = new CountDownLatch(1);
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n9\r\n: start\n\n\r\n");
			end.await(30, TimeUnit.SECONDS);
		};
		Invocation.Builder request = request(builder().readTimeout(0, TimeUnit.MILLISECONDS));
		try (Response response = request.get()) {
			InputStream in = response.readEntity(InputStream.class);
			assertEquals(9, in.readNBytes(9).length);
			CompletableFuture<Object> read = CompletableFuture.supplyAsync(() -> {
				try {
					return in.read();
				} catch (IOException e) {
					return e;
				}
			});
			// the reader waits, and nothing more will come
			assertThrows(TimeoutException.class, () -> read.get(300, TimeUnit.MILLISECONDS));
			in.close();
			Object result = read.get(5, TimeUnit.SECONDS);
			assertTrue(result instanceof IOException || Integer.valueOf(-1).equals(result), String.valueOf(result));
		} finally {
			end.countDown();
		}
	}

	@Test
	void drippingBodyIsEndedByTheDataRate() {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n");
			for (;;) {
				// never reaches the read timeout, and never ends
				send(socket, "a");
				Thread.sleep(50);
			}
		};
		// the rate is judged after as much waiting as the read timeout
		Invocation.Builder request = request(builder().readTimeout(500, TimeUnit.MILLISECONDS));
		long start = System.nanoTime();
		ProcessingException e = assertThrows(ProcessingException.class, () -> request.get(String.class));
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
		assertTrue(e.getMessage().contains("sjrws.client.min.data.rate"), e.getMessage());
	}

	@Test
	void slowBodyIsReadWithoutADataRate() {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 20\r\nConnection: close\r\n\r\n");
			for (int i = 0; i < 20; i++) {
				send(socket, "a");
				Thread.sleep(50);
			}
		};
		Invocation.Builder request = request(
				builder().readTimeout(500, TimeUnit.MILLISECONDS).property("sjrws.client.min.data.rate", 0));
		assertEquals("a".repeat(20), request.get(String.class));
	}

	private static final class Seen {

		final List<Throwable> errors = new CopyOnWriteArrayList<>();
		final CountDownLatch complete = new CountDownLatch(1);

		SseEventSource listen(SseEventSource source) {
			source.register(event -> {
			}, errors::add, complete::countDown);
			return source;
		}
	}

	@Test
	void eventSourceReportsAnEndlessError() throws Exception {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 500 Oops\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n");
			flood(socket);
		};
		client = builder().build();
		Seen seen = new Seen();
		try (SseEventSource source = seen.listen(SseEventSource.target(client.target(base())).build())) {
			source.open();
			assertTrue(seen.complete.await(10, TimeUnit.SECONDS));
			assertEquals(1, seen.errors.size());
			assertEquals(InternalServerErrorException.class, seen.errors.get(0).getClass());
		}
	}

	/** The value of the server must neither end the source nor silence it for ever. */
	@Test
	void eventSourceSurvivesAnyRetryAfter() throws Exception {
		handler = (socket, head) -> send(socket,
				"HTTP/1.1 503 Busy\r\nRetry-After: " + (heads.size() == 1 ? "9223372036854775807" : "0") + "\r\nContent-Length: 0\r\n\r\n");
		client = builder().build();
		Seen seen = new Seen();
		AtomicReference<Throwable> uncaught = new AtomicReference<>();
		Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
		Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> uncaught.set(failure));
		try (SseEventSource source = seen.listen(SseEventSource.target(client.target(base())).build())) {
			source.open();
			assertFalse(seen.complete.await(300, TimeUnit.MILLISECONDS), "the source must go on");
			assertTrue(source.isOpen());
			assertEquals(null, uncaught.get());
			long start = System.nanoTime();
			assertTrue(source.close(5, TimeUnit.SECONDS));
			assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
		} finally {
			Thread.setDefaultUncaughtExceptionHandler(previous);
		}
	}

	private static final String EVENTS = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n";

	/** Sends an event stream and ends the connection, so that the source connects again. */
	private static void events(Socket socket, String body) throws IOException {
		send(socket, EVENTS + body);
		socket.close();
	}

	/** The status 204 is how a server tells an event source to stop, see the HTML standard. */
	@Test
	void eventSourceEndsWithTheStatus204() throws Exception {
		handler = (socket, head) -> {
			if (heads.size() == 1) {
				events(socket, "data: first\n\n");
			} else {
				send(socket, "HTTP/1.1 204 No Content\r\n\r\n");
			}
		};
		client = builder().build();
		Seen seen = new Seen();
		List<String> received = new CopyOnWriteArrayList<>();
		try (SseEventSource source = SseEventSource.target(client.target(base())).reconnectingEvery(20, TimeUnit.MILLISECONDS).build()) {
			source.register(event -> received.add(event.readData()), seen.errors::add, seen.complete::countDown);
			source.open();
			assertTrue(seen.complete.await(10, TimeUnit.SECONDS), "the source did not end");
			assertFalse(source.isOpen());
			assertEquals(List.of("first"), received);
			assertEquals(List.of(), seen.errors, "the end which the server asked for is no error");
			Thread.sleep(300);
			assertEquals(2, heads.size(), "the source must not connect again");
		}
	}

	/**
	 * The source tells the server the last event it has delivered, so that the server continues behind
	 * it. An event which was cut off was not delivered: its id must not be used, or the event is lost.
	 * The server sets the time until the next attempt with a line "retry".
	 */
	@Test
	void eventSourceContinuesBehindTheLastDeliveredEvent() throws Exception {
		handler = (socket, head) -> {
			if (heads.size() == 1) {
				events(socket, "retry: 30\n\nid: 1\ndata: one\n\nid: 2\ndata: cut o");
			} else if (heads.size() == 2) {
				events(socket, "id: 2\ndata: two\n\n");
			} else {
				send(socket, "HTTP/1.1 204 No Content\r\n\r\n");
			}
		};
		client = builder().build();
		Seen seen = new Seen();
		List<String> received = new CopyOnWriteArrayList<>();
		long start = System.nanoTime();
		// without the line "retry" the test would take a minute
		try (SseEventSource source = SseEventSource.target(client.target(base())).reconnectingEvery(30, TimeUnit.SECONDS).build()) {
			source.register(event -> received.add(event.getId() + " " + event.readData()), seen.errors::add, seen.complete::countDown);
			source.open();
			assertTrue(seen.complete.await(20, TimeUnit.SECONDS), "the source did not use the time of the server: " + heads.size());
		}
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(15));
		assertEquals(List.of("1 one", "2 two"), received);
		assertEquals(3, heads.size());
		assertFalse(heads.get(0).toLowerCase(Locale.ROOT).contains("last-event-id"), heads.get(0));
		assertTrue(heads.get(1).contains("Last-Event-ID: 1\r\n"), "the cut off event 2 was not delivered: " + heads.get(1));
		assertTrue(heads.get(2).contains("Last-Event-ID: 2\r\n"), heads.get(2));
	}

	/** While the source waits for its next attempt nothing holds it, so closing must not take that time. */
	@Test
	void eventSourceIsClosedWhileItWaitsForTheNextAttempt() throws Exception {
		handler = (socket, head) -> events(socket, "data: first\n\n");
		client = builder().build();
		Seen seen = new Seen();
		CountDownLatch received = new CountDownLatch(1);
		AtomicInteger completed = new AtomicInteger();
		SseEventSource source = SseEventSource.target(client.target(base())).reconnectingEvery(60, TimeUnit.SECONDS).build();
		source.register(event -> received.countDown(), seen.errors::add, completed::incrementAndGet);
		source.open();
		assertTrue(received.await(10, TimeUnit.SECONDS));
		// the connection has ended and the source waits now
		for (long begin = System.nanoTime(); !sockets.isEmpty();) {
			assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(10), "the connection did not end");
			Thread.sleep(10);
		}
		Thread.sleep(100);
		long start = System.nanoTime();
		assertTrue(source.close(10, TimeUnit.SECONDS));
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3), "closing waited for the next attempt");
		assertFalse(source.isOpen());
		assertEquals(1, completed.get(), "told once that it is over");
		Thread.sleep(200);
		assertEquals(1, heads.size(), "a closed source must not connect again");
		assertEquals(1, completed.get());
	}

	@Test
	void eventSourceOfAClosedClientReportsIt() throws Exception {
		client = builder().build();
		SseEventSource source = SseEventSource.target(client.target(base())).build();
		Seen seen = new Seen();
		seen.listen(source);
		client.close();
		source.open();
		assertTrue(seen.complete.await(10, TimeUnit.SECONDS));
		assertEquals(1, seen.errors.size(), "told once, and not tried again");
		assertEquals(IllegalStateException.class, seen.errors.get(0).getClass());
		assertEquals(List.of(), heads);
	}

	@Test
	void asynchronousInvokersOfAClosedClient() {
		Invocation.Builder request = request(builder());
		client.close();
		assertThrows(IllegalStateException.class, request::async);
		assertThrows(IllegalStateException.class, request::rx);
	}

	/** Responses which are never closed must not leave anything behind that runs for ever. */
	@Test
	void unclosedResponsesLeaveNoTasks() {
		long before = ForkJoinPool.commonPool().getDelayedTaskCount();
		Invocation.Builder request = request(builder().readTimeout(1, TimeUnit.SECONDS));
		for (int i = 0; i < 50; i++) {
			assertTrue(request.get().hasEntity());
		}
		client.close();
		assertEquals(before, ForkJoinPool.commonPool().getDelayedTaskCount());
	}

	@Test
	void closingTheClientEndsABlockedRead() throws Exception {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 10\r\n\r\nab");
			Thread.sleep(20_000);
		};
		InputStream in = request(builder()).get(InputStream.class);
		assertEquals('a', in.read());
		assertEquals('b', in.read());
		Future<Integer> read = threads.submit(() -> {
			try {
				return in.read();
			} catch (IOException e) {
				return -2;
			}
		});
		Thread.sleep(100);
		client.close();
		assertTrue(read.get(5, TimeUnit.SECONDS) < 0);
	}

	/** What the reader below is asked for. */
	public record Broken() {
	}

	public static final class BrokenReader implements MessageBodyReader<Broken> {

		@Override
		public boolean isReadable(Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType) {
			return type == Broken.class;
		}

		@Override
		public Broken readFrom(Class<Broken> type, Type genericType, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, String> headers, InputStream in) throws IOException {
			throw new IOException("cannot read this");
		}
	}

	/**
	 * A reader which fails must not keep the connection of its response. In Jersey a pool with one
	 * connection was used up this way, and the next request waited for ever (Jersey issue 2873).
	 */
	@Test
	void failingReaderOfTheEntityReleasesTheConnection() throws Exception {
		Invocation.Builder request = request(builder().register(new BrokenReader()));
		for (int i = 0; i < 20; i++) {
			assertThrows(ProcessingException.class, () -> request.get(Broken.class));
			Response response = request.get();
			assertThrows(ProcessingException.class, () -> response.readEntity(Broken.class));
			assertEquals("ok", request.get(String.class), "after " + i + " failed readers");
		}
		// 60 requests: a transport may keep a few connections for the next ones, but not one for each failure
		await(() -> sockets.size() <= 3, "connections of failed readers stay open");
		assertTrue(sockets.size() <= 3, () -> "open connections after 40 failed readers: " + sockets.size());
	}

	/**
	 * Cancelling an asynchronous call ends its request: the connection is closed, nothing waits for a
	 * response nobody wants any more, and the client keeps working.
	 */
	@Test
	void cancellingAnAsynchronousCallEndsItsRequest() throws Exception {
		AtomicInteger ended = new AtomicInteger();
		handler = (socket, head) -> {
			try {
				// returns when the client closes the connection
				socket.getInputStream().read();
			} finally {
				ended.incrementAndGet();
			}
		};
		Invocation.Builder request = request(builder());

		Future<Response> future = request.async().get();
		await(() -> heads.size() == 1, "the request did not arrive");
		assertTrue(future.cancel(true));
		assertTrue(future.isCancelled());
		await(() -> ended.get() == 1, "the connection of a cancelled Future stays open");

		CompletableFuture<Response> stage = request.rx().get().toCompletableFuture();
		await(() -> heads.size() == 2, "the request did not arrive");
		assertTrue(stage.cancel(true));
		await(() -> ended.get() == 2, "the connection of a cancelled CompletionStage stays open");

		handler = (socket, head) -> send(socket, OK);
		assertEquals("ok", request.get(String.class));
		assertEquals("ok", request.async().get().get(5, TimeUnit.SECONDS).readEntity(String.class));
	}

	/** An answer nobody asked for must not become the answer to the next request (CWE-444). */
	@Test
	void secondResponseIsNotUsedForTheNextRequest() {
		Set<Socket> known = ConcurrentHashMap.newKeySet();
		String one = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 1\r\n\r\n";
		handler = (socket, head) -> send(socket, known.add(socket) ? one + "A" + one + "B" : one + "C");
		client = builder().build();
		// the surplus response and the next request race, so once is not enough
		for (int round = 0; round < 100; round++) {
			known.clear();
			assertEquals("A", client.target(base()).path("one").request().get(String.class));
			String second;
			try {
				second = client.target(base()).path("two").request().get(String.class);
			} catch (ProcessingException e) {
				second = "failed";
			}
			assertNotEquals("B", second, "round " + round);
		}
	}

	@Test
	void contradictingLengthsAreRejected() {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 3\r\nContent-Length: 5\r\n\r\nabcdefgh");
			socket.close();
		};
		assertThrows(ProcessingException.class, () -> request(builder()).get(String.class));
	}

	/** The application should close every response. If it does not, nothing must stay in use for ever. */
	@Test
	void droppedResponseReleasesWhatItHolds() throws Exception {
		ExtensionSet set = new ExtensionSet(List.of());
		Connections connections = new Connections(Map.of("sjrws.client.read.timeout", 200));
		client = new ClientImpl(new Config(RuntimeType.CLIENT), connections, false, () -> set);
		assertEquals(200, client.target(base()).request().get().getStatus());
		AtomicBoolean released = new AtomicBoolean();
		set.retire(() -> released.set(true));
		await(() -> {
			System.gc();
			return released.get();
		}, "the response is not reachable any more, so nobody can read it");
	}

	/** Only known to an extension which can be removed. */
	public record Foo(String text) {
	}

	private static final class FooReader implements MessageBodyReader<Foo> {

		@Override
		public boolean isReadable(Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType) {
			return type == Foo.class;
		}

		@Override
		public Foo readFrom(Class<Foo> type, Type genericType, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, String> headers, InputStream in) throws IOException {
			return new Foo(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		}
	}

	/** What happens in OSGi when an extension goes or the configuration changes between the headers and the entity. */
	@Test
	void responseKeepsWhatItsRequestUsed() {
		ExtensionSet with = new ExtensionSet(List.of(new ExtensionSet.Extension(new FooReader(), List.of(MessageBodyReader.class))));
		AtomicReference<ExtensionSet> current = new AtomicReference<>(with);
		Connections connections = new Connections(Map.of());
		client = new ClientImpl(new Config(RuntimeType.CLIENT), connections, true, current::get);

		Response response = client.target(base()).request().get();
		current.set(new ExtensionSet(List.of()));
		AtomicBoolean released = new AtomicBoolean();
		with.retire(() -> released.set(true));
		assertFalse(released.get(), "the response is not read yet");
		assertEquals(new Foo("ok"), response.readEntity(Foo.class));
		assertTrue(released.get());

		response = client.target(base()).request().get();
		connections.retire();
		assertEquals("ok", response.readEntity(String.class));
		assertThrows(IllegalStateException.class, () -> client.target(base()).request().get(), "the connections are closed now");

		Connections abandoned = new Connections(Map.of());
		Client other = new ClientImpl(new Config(RuntimeType.CLIENT), abandoned, true, current::get);
		Response unread = other.target(base()).request().get();
		abandoned.retire();
		unread.close();
		assertThrows(IllegalStateException.class, () -> other.target(base()).request().get(), "closing releases as well");
	}

	private static final String PIECE = ": keepalive\n\n";

	/**
	 * The server only sends the next piece after the client has read the one before, so a piece which waits in the
	 * transport for more data ends in the read timeout. After the last one the server is silent.
	 *
	 * @param chunked whether the body consists of chunks, otherwise it ends with the connection
	 * @param pause   milliseconds before each piece, all of them together are longer than the read timeout
	 */
	private void piecesAreReadAtOnce(boolean chunked, int pieces, long pause) throws Exception {
		Semaphore read = new Semaphore(0);
		CountDownLatch silence = new CountDownLatch(1);
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n" + (chunked ? "Transfer-Encoding: chunked\r\n" : "") + "\r\n");
			for (int i = 0; i < pieces; i++) {
				Thread.sleep(pause);
				send(socket, chunked ? Integer.toHexString(PIECE.length()) + "\r\n" + PIECE + "\r\n" : PIECE);
				read.acquire();
			}
			silence.await(30, TimeUnit.SECONDS);
		};
		Invocation.Builder request = request(builder().readTimeout(500, TimeUnit.MILLISECONDS))
				.accept(MediaType.SERVER_SENT_EVENTS);
		try (Response response = request.get(); InputStream in = response.readEntity(InputStream.class)) {
			for (int i = 0; i < pieces; i++) {
				assertEquals(PIECE, new String(in.readNBytes(PIECE.length()), StandardCharsets.ISO_8859_1), "piece " + i);
				read.release();
			}
			// the read timeout counts from the last piece, not from the request
			long start = System.nanoTime();
			assertThrows(SocketTimeoutException.class, in::read);
			long waited = System.nanoTime() - start;
			assertTrue(waited > TimeUnit.MILLISECONDS.toNanos(400), "too early: " + waited);
			assertTrue(waited < TimeUnit.SECONDS.toNanos(5), "too late: " + waited);
		} finally {
			silence.countDown();
		}
	}

	/** Returns when the client has closed the connection, a reset is as good as an orderly end. */
	private static void awaitEnd(Socket socket) {
		try {
			while (socket.getInputStream().read() >= 0) {
				// nothing but the end is expected
			}
		} catch (IOException e) {
			// reset
		}
	}

	@Test
	void everyChunkOfAStreamIsReadAtOnce() throws Exception {
		piecesAreReadAtOnce(true, 4, 0);
	}

	/** Nothing but the end of the connection tells the transport that a piece is complete. */
	@Test
	void everyPieceOfABodyWithoutLengthIsReadAtOnce() throws Exception {
		piecesAreReadAtOnce(false, 4, 0);
	}

	@Test
	void slowChunksNeverReachTheReadTimeout() throws Exception {
		piecesAreReadAtOnce(true, 5, 150);
	}

	@Test
	void slowPiecesOfABodyWithoutLengthNeverReachTheReadTimeout() throws Exception {
		piecesAreReadAtOnce(false, 5, 150);
	}

	/** A zero length read must not wait for data, {@link InputStream#readNBytes(int)} relies on it. */
	@Test
	void readingNothingDoesNotWait() throws Exception {
		CountDownLatch end = new CountDownLatch(1);
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n");
			end.await(30, TimeUnit.SECONDS);
		};
		Invocation.Builder request = request(builder().readTimeout(0, TimeUnit.MILLISECONDS));
		try (Response response = request.get(); InputStream in = response.readEntity(InputStream.class)) {
			CompletableFuture<Integer> read = CompletableFuture.supplyAsync(() -> {
				try {
					return in.read(new byte[1], 0, 0);
				} catch (IOException e) {
					throw new CompletionException(e);
				}
			});
			assertEquals(0, read.get(5, TimeUnit.SECONDS));
		} finally {
			end.countDown();
		}
	}

	/** An event source of an application waits for single small events, each has to arrive without the next one. */
	@Test
	void eventSourceGetsEverySmallEventAtOnce() throws Exception {
		Semaphore received = new Semaphore(0);
		CountDownLatch gone = new CountDownLatch(1);
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n");
			for (int i = 0; i < 3; i++) {
				send(socket, "9\r\ndata: " + i + "\n\n\r\n");
				received.acquire();
			}
			awaitEnd(socket);
			gone.countDown();
		};
		client = builder().readTimeout(0, TimeUnit.MILLISECONDS).build();
		List<String> events = new CopyOnWriteArrayList<>();
		SseEventSource source = SseEventSource.target(client.target(base())).build();
		try {
			source.register(event -> {
				events.add(event.readData());
				received.release();
			});
			source.open();
			await(() -> events.size() == 3, "the events did not arrive one by one: " + events);
			assertEquals(List.of("0", "1", "2"), events);
		} finally {
			long start = System.nanoTime();
			assertTrue(source.close(5, TimeUnit.SECONDS));
			assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
		}
		assertTrue(gone.await(5, TimeUnit.SECONDS), "the connection of a closed source stays open");
	}

	private static void chunk(Socket socket, String text) throws IOException {
		byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
		OutputStream out = socket.getOutputStream();
		out.write((Integer.toHexString(bytes.length) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
		out.write(bytes);
		out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
		out.flush();
	}

	/**
	 * The lines of an event stream end with LF, CR or both, and the pieces in which they arrive end
	 * anywhere: in a line, between CR and LF, in a character. A line can be longer than any buffer.
	 */
	@Test
	void eventSourceReadsLinesInAnyPieces() throws Exception {
		String large = "\u00e4\u20ac".repeat(20_000);
		// each piece is sent when the event before it has arrived, so they are not joined on the way
		String[][] pieces = { { "data: one\n\n" }, { "data: t", "wo\r\n\r\n" }, { "data: three\r", "\n\r", "\n" },
				{ "data: four\r\rdata: five\n\n" }, { ": comment\nevent: named\nid: 7\nda", "ta: six\nda", "ta: 6\n", "\n" },
				{ "data: " + large.substring(0, 15_001), large.substring(15_001) + "\n\n" }, { "data\n\n" },
				// a field is known by its whole name, and only one space belongs to the colon
				{ "database: no\ndat: no\nDATA: no\ndata:close\ndata:  wide\nevents: no\nidle: no\n\n" }, { "data: last\r\n", "\r\n" } };
		List<String> expected = List.of("one", "two", "three", "four", "five", "named/7/six\n6", large, "", "close\n wide", "last");
		Semaphore received = new Semaphore(0);
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n");
			for (String[] event : pieces) {
				for (String piece : event) {
					chunk(socket, piece);
					// long enough that the piece is usually read alone, and no event depends on it
					Thread.sleep(2);
				}
				received.acquire(event[0].contains("five") ? 2 : 1);
			}
			awaitEnd(socket);
		};
		client = builder().readTimeout(0, TimeUnit.MILLISECONDS).build();
		List<String> events = new CopyOnWriteArrayList<>();
		try (SseEventSource source = SseEventSource.target(client.target(base())).build()) {
			source.register(event -> {
				events.add((event.getName() == null ? "" : event.getName() + "/" + event.getId() + "/") + event.readData());
				received.release();
			});
			source.open();
			await(() -> events.size() == expected.size(), "not all events arrived: " + events.size());
			assertEquals(expected, events);
		}
	}

	/** Nothing else ends a stream nobody reads to its end, so the connection must not stay with the server. */
	@Test
	void closingAnOpenStreamClosesItsConnection() throws Exception {
		CountDownLatch gone = new CountDownLatch(1);
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n9\r\n: start\n\n\r\n");
			awaitEnd(socket);
			gone.countDown();
		};
		Invocation.Builder request = request(builder().readTimeout(0, TimeUnit.MILLISECONDS));
		try (Response response = request.get()) {
			InputStream in = response.readEntity(InputStream.class);
			assertEquals(9, in.readNBytes(9).length);
			in.close();
			assertTrue(gone.await(5, TimeUnit.SECONDS), "the connection of a closed stream stays open");
		}
	}

	/** What a parser returns that stops after the value: at the last brace of a JSON document. */
	public record Document(String text) {
	}

	/** Never asks for more than the value, so it does not see the end of the entity. */
	public static final class DocumentReader implements MessageBodyReader<Document> {

		@Override
		public boolean isReadable(Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType) {
			return type == Document.class;
		}

		@Override
		public Document readFrom(Class<Document> type, Type genericType, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, String> headers, InputStream in) throws IOException {
			StringBuilder text = new StringBuilder();
			for (int b = in.read(); b >= 0; b = in.read()) {
				text.append((char) b);
				if (b == '}') {
					break;
				}
			}
			return new Document(text.toString());
		}
	}

	private static final int CALLS = 30;

	/**
	 * Fails if calls one after another need new connections. A few are possible: some transports give a
	 * connection back in another thread, and the next call can be faster than that.
	 */
	private void assertOneConnection(String what, Runnable call) {
		call.run();
		int before = accepted.get();
		for (int i = 0; i < CALLS; i++) {
			call.run();
		}
		int opened = accepted.get() - before;
		assertTrue(opened <= CALLS / 10, () -> CALLS + " calls with " + what + " opened " + opened + " connections");
	}

	/**
	 * Calls one after another use one connection. A new one for each of them costs the client and the
	 * server several times the work of the call itself, and a parser never reads the end of its entity.
	 */
	@Test
	void sequentialCallsUseOneConnection() {
		String json = "{\"a\":1}";
		handler = (socket, head) -> {
			body(socket.getInputStream(), head);
			if (head.startsWith("POST /p/none")) {
				send(socket, "HTTP/1.1 204 No Content\r\n\r\n");
			} else if (head.startsWith("POST /p/empty")) {
				send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
			} else if (head.startsWith("POST /p/late")) {
				// as servers do which flush the entity and write its end when the resource method has returned
				send(socket, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n7\r\n" + json + "\r\n");
				Thread.sleep(2);
				send(socket, "0\r\n\r\n");
			} else if (head.startsWith("POST /p/chunked")) {
				send(socket, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n7\r\n" + json
						+ "\r\n0\r\n\r\n");
			} else {
				send(socket, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 7\r\n\r\n" + json);
			}
		};
		client = builder().register(DocumentReader.class).build();
		Entity<String> entity = Entity.entity(json, MediaType.APPLICATION_JSON);
		assertOneConnection("an entity that is read to its end",
				() -> assertEquals(json, client.target(base()).path("p/length").request().post(entity, String.class)));
		assertOneConnection("an entity with a length whose reader stops after the value",
				() -> assertEquals(json, client.target(base()).path("p/length").request().post(entity, Document.class).text()));
		assertOneConnection("a chunked entity whose reader stops after the value",
				() -> assertEquals(json, client.target(base()).path("p/chunked").request().post(entity, Document.class).text()));
		assertOneConnection("a chunked entity whose end comes after the value",
				() -> assertEquals(json, client.target(base()).path("p/late").request().post(entity, Document.class).text()));
		assertOneConnection("an entity that is read from the response", () -> {
			try (Response response = client.target(base()).path("p/length").request().post(entity)) {
				assertEquals(json, response.readEntity(Document.class).text());
			}
		});
		assertOneConnection("a response without an entity", () -> {
			try (Response response = client.target(base()).path("p/none").request().post(entity)) {
				assertEquals(204, response.getStatus());
			}
		});
		assertOneConnection("a response with an empty entity", () -> {
			try (Response response = client.target(base()).path("p/empty").request().post(entity)) {
				assertEquals(200, response.getStatus());
			}
		});
	}

	/** Many applications only look at the status. The few bytes of the entity are there, so they are taken. */
	@Test
	void closingASmallUnreadEntityKeepsTheConnection() {
		handler = (socket, head) -> {
			body(socket.getInputStream(), head);
			send(socket, OK);
		};
		client = builder().build();
		assertOneConnection("a small entity that is closed unread", () -> {
			try (Response response = client.target(base()).path("p").request().post(Entity.entity("{}", MediaType.APPLICATION_JSON))) {
				assertEquals(200, response.getStatus());
				// waits for the first byte: only what has arrived is taken, and the test must not depend on its speed
				assertTrue(response.hasEntity());
			}
		});
	}

	/**
	 * An application which reads a stream by its own rules stops at the part it takes for the last one and
	 * closes the response without asking for the end. The end has arrived with that part, so the connection
	 * is used again.
	 */
	@Test
	void closingAStreamWhoseEndHasArrivedKeepsTheConnection() {
		handler = (socket, head) -> send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
				+ "Transfer-Encoding: chunked\r\n\r\nb\r\nevent: end\n\r\n0\r\n\r\n");
		client = builder().build();
		assertOneConnection("a stream that is closed after its last part", () -> {
			try (Response response = client.target(base()).path("p").request().get()) {
				assertEquals("event: end\n",
						new String(response.readEntity(InputStream.class).readNBytes(11), StandardCharsets.ISO_8859_1));
			} catch (IOException e) {
				throw new AssertionError(e);
			}
		});
	}

	/**
	 * The end of the entity arrives while the application closes the response. Whoever wins, the next
	 * request must not get a connection that is about to be closed.
	 */
	@Test
	void closingAResponseWhileItsEndArrivesDoesNotBreakTheNextRequest() {
		handler = (socket, head) -> {
			body(socket.getInputStream(), head);
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nok\r\n");
			send(socket, "0\r\n\r\n");
		};
		client = builder().build();
		// a request with an entity is not repeated, so a connection that is lost under it shows
		for (int round = 0; round < 5000; round++) {
			try (Response response = client.target(base()).path("p").request().post(Entity.text("x"))) {
				assertEquals(200, response.getStatus(), "round " + round);
				// the stream is closed as soon as the content is there, and the end follows at once
				assertEquals(2, response.readEntity(InputStream.class).readNBytes(2).length);
			} catch (ProcessingException | IOException e) {
				throw new AssertionError("round " + round, e);
			}
		}
	}

	/** A small entity is sent with its length: chunks would cost the server a second read and more parsing. */
	@Test
	void smallEntityIsSentWithItsLength() {
		handler = (socket, head) -> {
			body(socket.getInputStream(), head);
			send(socket, OK);
		};
		assertEquals("ok", request(builder()).post(Entity.entity("{\"a\":1}", MediaType.APPLICATION_JSON), String.class));
		String head = heads.get(0).toLowerCase(Locale.ROOT);
		assertTrue(head.contains("content-length: 7\r\n"), head);
		assertFalse(head.contains("transfer-encoding"), head);
		assertFalse(head.contains("expect:"), head);
		assertFalse(head.contains("connection: close"), head);
	}

	/** What the server got of the entity whose writer failed: its bytes if it took the body for complete, otherwise -1. */
	private long sentBy(Throwable failure) throws Exception {
		AtomicLong complete = new AtomicLong(-1);
		handler = (socket, head) -> {
			complete.set(body(socket.getInputStream(), head));
			send(socket, OK);
		};
		StreamingOutput broken = out -> {
			out.write("0123456789".getBytes(StandardCharsets.ISO_8859_1));
			out.flush();
			switch (failure) {
			case IOException e -> throw e;
			case RuntimeException e -> throw e;
			case Error e -> throw e;
			default -> throw new IllegalArgumentException(failure);
			}
		};
		Invocation.Builder request = request(builder().readTimeout(3, TimeUnit.SECONDS));
		assertThrows(ProcessingException.class, () -> request.post(Entity.entity(broken, MediaType.APPLICATION_OCTET_STREAM)).close(),
				() -> "the writer of the entity failed with " + failure + ", and the server took " + complete.get()
						+ " bytes for the whole entity");
		// the server may not even have got the head, but if it did it must not wait for the rest
		await(sockets::isEmpty, "the connection of the request which failed is still open");
		return complete.get();
	}

	/** A writer which fails must not leave a request which looks complete: the server would work with half an entity. */
	@Test
	void entityWhoseWriterFailsIsNotSentAsComplete() throws Exception {
		assertEquals(-1, sentBy(new IOException("The source broke")));
	}

	@Test
	void entityWhoseWriterFailsWithARuntimeExceptionIsNotSentAsComplete() throws Exception {
		assertEquals(-1, sentBy(new IllegalStateException("The source broke")));
	}

	/** The same for an error, as a class which is missing after a bundle was refreshed or a full heap. */
	@Test
	void entityWhoseWriterFailsWithAnErrorIsNotSentAsComplete() throws Exception {
		assertEquals(-1, sentBy(new AssertionError("The source broke")));
	}

	/**
	 * The application asked for a text and not for events, so a server must not switch off the data rate
	 * with a header of its own.
	 */
	@Test
	void drippingBodyWhichClaimsToBeAnEventStreamIsEndedByTheDataRate() {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n");
			// never reaches the read timeout, and ends after four seconds so that the test does
			for (int i = 0; i < 80; i++) {
				send(socket, "a");
				Thread.sleep(50);
			}
			socket.close();
		};
		Invocation.Builder request = request(builder().readTimeout(500, TimeUnit.MILLISECONDS));
		long start = System.nanoTime();
		AtomicReference<String> read = new AtomicReference<>();
		ProcessingException e = assertThrows(ProcessingException.class, () -> read.set(request.get(String.class)),
				() -> "the whole dripping body was read, " + read.get().length() + " bytes in "
						+ TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + " ms");
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
		assertTrue(e.getMessage().contains("sjrws.client.min.data.rate"), e.getMessage());
	}

	private static final int HUGE = 4 * 1024 * 1024;

	/**
	 * Sends a response of which one part is far longer than any honest server needs, and expects the client
	 * to give up instead of collecting it.
	 *
	 * @param before what comes before the huge part
	 * @param fill   the text the huge part is made of
	 * @param after  what ends the response, so that a client without a limit gets a valid one
	 */
	private void assertRefused(String before, String fill, String after) {
		AtomicLong written = new AtomicLong();
		handler = (socket, head) -> {
			send(socket, before);
			byte[] block = fill.repeat(8 * 1024 / fill.length()).getBytes(StandardCharsets.ISO_8859_1);
			OutputStream out = socket.getOutputStream();
			for (int sent = 0; sent < HUGE; sent += block.length) {
				out.write(block);
				written.addAndGet(block.length);
			}
			send(socket, after);
		};
		Invocation.Builder request = request(builder().readTimeout(10, TimeUnit.SECONDS));
		AtomicReference<String> read = new AtomicReference<>();
		assertThrows(ProcessingException.class, () -> read.set(request.get(String.class)),
				() -> "the client took all " + written.get() + " bytes and returned \"" + read.get() + "\"");
	}

	/** Otherwise a server fills the memory of the client with a single line. */
	@Test
	void endlessHeaderLineIsRefused() {
		assertRefused("HTTP/1.1 200 OK\r\nX-Long: ", "a", "\r\nContent-Length: 2\r\n\r\nok");
	}

	@Test
	void endlessNumberOfHeadersIsRefused() {
		assertRefused("HTTP/1.1 200 OK\r\n", "X-Many: a\r\n", "Content-Length: 2\r\n\r\nok");
	}

	@Test
	void endlessLineOfAChunkSizeIsRefused() {
		assertRefused("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n2;ext=", "a",
				"\r\nok\r\n0\r\n\r\n");
	}

	@Test
	void endlessTrailersAreRefused() {
		assertRefused("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nok\r\n0\r\n",
				"X-Many: a\r\n", "\r\n");
	}

	/** @return how the call ended: the status, or the failure */
	private Object endOf(String response) throws Exception {
		CountDownLatch end = new CountDownLatch(1);
		handler = (socket, head) -> {
			send(socket, response);
			end.await(40, TimeUnit.SECONDS);
		};
		Invocation.Builder request = request(builder().readTimeout(500, TimeUnit.MILLISECONDS));
		CompletableFuture<Object> call = new CompletableFuture<>();
		Thread caller = Thread.ofPlatform().daemon().start(() -> {
			try (Response received = request.get()) {
				call.complete(received.getStatus());
			} catch (Throwable e) {
				call.complete(e);
			}
		});
		try {
			return call.get(10, TimeUnit.SECONDS);
		} catch (TimeoutException e) {
			throw new AssertionError("The call has not ended after 10 s with a read timeout of 500 ms, it waits in "
					+ Stream.of(caller.getStackTrace()).filter(f -> f.getClassName().startsWith("org.gecko.")).limit(3).toList(), e);
		} finally {
			end.countDown();
		}
	}

	private static final String NOTHING_AND_CHUNKS = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nTransfer-Encoding: chunked\r\n\r\n";

	/** The setup of the next test, with the end of the chunks: every transport comes to an end with it. */
	@Test
	void lengthZeroWithCompleteChunksComesToAnEnd() throws Exception {
		Object end = endOf(NOTHING_AND_CHUNKS + "0\r\n\r\n");
		assertTrue(Integer.valueOf(200).equals(end) || end instanceof ProcessingException, String.valueOf(end));
	}

	/**
	 * A response which announces no entity and chunks at once, and then nothing: the transport may wait for
	 * the chunks, so the call must have its timeouts here as well.
	 */
	@Test
	void lengthZeroWithChunksWhichNeverComeIsEndedByATimeout() throws Exception {
		Object end = endOf(NOTHING_AND_CHUNKS);
		assertTrue(Integer.valueOf(200).equals(end) || end instanceof ProcessingException, String.valueOf(end));
	}

	/** @return the heads of the requests of an event source whose first connection ended behind an event with this id */
	private List<String> reconnectsAfter(String id, List<String> received, Seen seen) throws Exception {
		handler = (socket, head) -> {
			if (heads.size() == 1) {
				socket.getOutputStream().write((EVENTS + "id: " + id + "\ndata: first\n\n").getBytes(StandardCharsets.UTF_8));
				socket.close();
			} else if (heads.size() == 2) {
				events(socket, "data: second\n\n");
			} else {
				send(socket, "HTTP/1.1 204 No Content\r\n\r\n");
			}
		};
		client = builder().build();
		try (SseEventSource source = SseEventSource.target(client.target(base())).reconnectingEvery(100, TimeUnit.MILLISECONDS).build()) {
			source.register(event -> received.add(event.getId() + " " + event.readData()), seen.errors::add, seen.complete::countDown);
			source.open();
			// ten attempts are enough to see whether one of them reaches the server
			seen.complete.await(3, TimeUnit.SECONDS);
		}
		return List.copyOf(heads);
	}

	/** The setup of the next two tests with an id which every header can carry. */
	@Test
	void eventSourceConnectsAgainAfterAnId() throws Exception {
		List<String> received = new CopyOnWriteArrayList<>();
		Seen seen = new Seen();
		List<String> requests = reconnectsAfter("order-1", received, seen);
		assertEquals(List.of(), seen.errors);
		assertEquals(3, requests.size());
		assertEquals(List.of("order-1 first", "order-1 second"), received);
		assertTrue(requests.get(1).contains("Last-Event-ID: order-1\r\n"), requests.get(1));
	}

	/** An event stream is UTF-8, so an id may have any character. The HTML standard sends it back as UTF-8. */
	@Test
	void eventSourceConnectsAgainAfterAnIdWhichIsNotLatin() throws Exception {
		String id = "\u8ba2\u53551";
		List<String> received = new CopyOnWriteArrayList<>();
		Seen seen = new Seen();
		List<String> requests = reconnectsAfter(id, received, seen);
		assertEquals(List.of(), seen.errors.stream().map(Throwable::toString).distinct().toList(), "errors of " + seen.errors.size()
				+ " attempts, requests at the server: " + requests.size());
		assertEquals(3, requests.size());
		assertEquals(id + " first", received.get(0));
		assertEquals(2, received.size(), "the event behind the first connection was lost");
		// the server of this test reads the head byte by byte
		String sent = new String(id.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
		if (Set.of("jdk", "apache").contains(ServiceLoader.load(ClientTransport.class).iterator().next().name())) {
			// they would send question marks, which is the id of another event or of none
			assertFalse(requests.get(1).contains("Last-Event-ID"), requests.get(1));
		} else {
			assertTrue(requests.get(1).contains("Last-Event-ID: " + sent + "\r\n"), requests.get(1));
		}
	}

	/** Whether the id is sent or dropped, the source must connect again: a server could silence it for ever. */
	@Test
	void eventSourceConnectsAgainAfterAnIdWithAControlCharacter() throws Exception {
		List<String> received = new CopyOnWriteArrayList<>();
		Seen seen = new Seen();
		List<String> requests = reconnectsAfter("a\u0001b", received, seen);
		assertEquals(List.of(), seen.errors.stream().map(Throwable::toString).distinct().toList(), "errors of " + seen.errors.size()
				+ " attempts, requests at the server: " + requests.size());
		assertEquals(3, requests.size());
		assertEquals(2, received.size(), "the event behind the first connection was lost");
	}

	/** A server cannot make the source connect again without a pause. */
	@Test
	void eventSourcePausesAlthoughTheServerWantsNoPause() throws Exception {
		handler = (socket, head) -> {
			if (heads.size() == 1) {
				events(socket, "retry: 0\n\ndata: first\n\n");
			} else {
				send(socket, "HTTP/1.1 503 Busy\r\nRetry-After: 0\r\nContent-Length: 0\r\n\r\n");
			}
		};
		client = builder().build();
		Seen seen = new Seen();
		try (SseEventSource source = seen.listen(SseEventSource.target(client.target(base())).build())) {
			source.open();
			Thread.sleep(1000);
			int attempts = heads.size();
			assertTrue(attempts > 1 && attempts <= 12, attempts + " attempts in a second");
		}
	}

	/** The server asks for a pause of days, and nobody but the client can end the source then. */
	@Test
	void waitingEventSourceEndsWithItsClient() throws Exception {
		handler = (socket, head) -> events(socket, "retry: 999999999\n\ndata: first\n\n");
		client = builder().build();
		Seen seen = new Seen();
		CountDownLatch received = new CountDownLatch(1);
		SseEventSource source = SseEventSource.target(client.target(base())).build();
		source.register(event -> received.countDown(), seen.errors::add, seen.complete::countDown);
		source.open();
		try {
			assertTrue(received.await(10, TimeUnit.SECONDS));
			Thread.sleep(200);
			client.close();
			assertTrue(seen.complete.await(5, TimeUnit.SECONDS), "the source still waits");
			assertFalse(source.isOpen());
		} finally {
			source.close();
		}
	}

	/** The HTML standard allows one byte order mark before the first line. */
	@Test
	void byteOrderMarkOfAnEventStreamIsIgnored() throws Exception {
		handler = (socket, head) -> {
			if (heads.size() == 1) {
				socket.getOutputStream().write((EVENTS + "\ufeffdata: first\n\n").getBytes(StandardCharsets.UTF_8));
				socket.close();
			} else {
				send(socket, "HTTP/1.1 204 No Content\r\n\r\n");
			}
		};
		client = builder().build();
		Seen seen = new Seen();
		List<String> received = new CopyOnWriteArrayList<>();
		try (SseEventSource source = SseEventSource.target(client.target(base())).reconnectingEvery(20, TimeUnit.MILLISECONDS).build()) {
			source.register(event -> received.add(event.readData()), seen.errors::add, seen.complete::countDown);
			source.open();
			assertTrue(seen.complete.await(10, TimeUnit.SECONDS));
		}
		assertEquals(List.of("first"), received);
	}

	/** A value arrives as it is or the request is not sent, but never with other characters. */
	@Test
	void headerValuesArriveUnchangedOrNotAtAll() {
		handler = (socket, head) -> send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
		client = builder().build();
		for (String value : List.of("plain", "M\u00fcller", "a\u0085b")) {
			int before = heads.size();
			try (Response response = client.target(base()).request().header("X-Name", value).get()) {
				assertEquals(200, response.getStatus());
				// the server of this test reads the head byte by byte
				assertTrue(heads.get(before).contains("X-Name: " + value + "\r\n"), heads.get(before));
			} catch (ProcessingException | IllegalArgumentException e) {
				assertEquals(before, heads.size(), "the request was sent");
				assertFalse("plain".equals(value), e.toString());
				assertTrue(e.toString().contains("The value of a header contains a character which cannot be sent"), e.toString());
			}
		}
	}

	/** The address decides about the host. Who sets another one has to learn that it has no effect. */
	@Test
	void ignoredHostIsLogged() {
		handler = (socket, head) -> send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
		client = builder().build();
		List<String> messages = new CopyOnWriteArrayList<>();
		Logger logger = Logger.getLogger("org.gecko.sjrws.client.InvocationImpl");
		logger.setFilter(entry -> {
			messages.add(entry.getMessage() + Arrays.toString(entry.getParameters()));
			return true;
		});
		try {
			client.target(base()).request().header("Host", "virtual.example").get().close();
		} finally {
			logger.setFilter(null);
		}
		assertFalse(heads.get(0).contains("virtual.example"), heads.get(0));
		assertTrue(messages.stream().anyMatch(m -> m.toLowerCase(Locale.ROOT).contains("host")), messages.toString());
	}

	/** A limit for the whole call also has to end the wait for a server which never answers. */
	@Test
	void totalTimeoutEndsTheWaitForTheHeaders() {
		handler = (socket, head) -> Thread.sleep(20_000);
		client = builder().readTimeout(0, TimeUnit.MILLISECONDS).property("sjrws.client.total.timeout", 500).build();
		long start = System.nanoTime();
		ProcessingException e = assertThrows(ProcessingException.class, () -> client.target(base()).request().get());
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(8), "the timeout came too late");
		assertTrue(e.getMessage().contains("500 ms") && e.getMessage().contains("sjrws.client.total.timeout"), e.getMessage());
	}

	/** Who cancels a call needs the thread which reads its response back. */
	@Test
	void interruptEndsReadingTheBody() throws Exception {
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nbegin");
			Thread.sleep(20_000);
		};
		client = builder().build();
		CountDownLatch begun = new CountDownLatch(1);
		AtomicReference<Object> result = new AtomicReference<>();
		Thread reader = Thread.startVirtualThread(() -> {
			try (Response response = client.target(base()).request().get(); InputStream in = response.readEntity(InputStream.class)) {
				in.readNBytes(5);
				begun.countDown();
				result.set(in.read());
			} catch (IOException | RuntimeException e) {
				result.set(e);
			}
		});
		assertTrue(begun.await(10, TimeUnit.SECONDS));
		Thread.sleep(100);
		reader.interrupt();
		assertTrue(reader.join(Duration.ofSeconds(5)), "the thread still reads");
		assertTrue(result.get() instanceof IOException, String.valueOf(result.get()));
	}

	/** A small response can become a huge one in an interceptor which unpacks it. */
	@Test
	void unpackedEntityIsLimited() {
		ByteArrayOutputStream packed = new ByteArrayOutputStream();
		try (GZIPOutputStream out = new GZIPOutputStream(packed)) {
			out.write(new byte[200_000]);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		handler = (socket, head) -> {
			send(socket, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + packed.size() + "\r\n\r\n");
			socket.getOutputStream().write(packed.toByteArray());
		};
		ReaderInterceptor unpack = context -> {
			context.setInputStream(new GZIPInputStream(context.getInputStream()));
			return context.proceed();
		};
		client = builder().property("sjrws.client.max.entity.size", 100_000).register(unpack).build();
		ProcessingException e = assertThrows(ProcessingException.class, () -> client.target(base()).request().get(String.class));
		assertTrue(String.valueOf(e.getCause()).contains("sjrws.client.max.entity.size"), String.valueOf(e.getCause()));
		try (Response response = client.target(base()).request().get(); InputStream in = response.readEntity(InputStream.class)) {
			assertEquals(200_000, in.readAllBytes().length, "the application reads this itself");
		} catch (IOException failure) {
			throw new UncheckedIOException(failure);
		}
		client.close();
		client = builder().property("sjrws.client.max.entity.size", 200_000).register(unpack).build();
		assertEquals(200_000, client.target(base()).request().get(String.class).length());
	}

	/** A feature can take its time, for example for a request of its own. Only those who need it wait for it. */
	@Test
	void slowFeatureDoesNotStopOtherTargets() throws Exception {
		handler = (socket, head) -> send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
		client = builder().build();
		CountDownLatch configuring = new CountDownLatch(1);
		CountDownLatch go = new CountDownLatch(1);
		AtomicInteger configured = new AtomicInteger();
		Feature slow = context -> {
			configured.incrementAndGet();
			configuring.countDown();
			try {
				return go.await(10, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				return false;
			}
		};
		WebTarget target = client.target(base()).register(slow);
		List<Future<Integer>> waiting = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			waiting.add(threads.submit(() -> {
				try (Response response = target.request().get()) {
					return response.getStatus();
				}
			}));
		}
		assertTrue(configuring.await(10, TimeUnit.SECONDS));
		long start = System.nanoTime();
		client.target(base()).request().get().close();
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "the request waited for the feature of another target");
		go.countDown();
		for (Future<Integer> request : waiting) {
			assertEquals(200, request.get(10, TimeUnit.SECONDS));
		}
		assertEquals(1, configured.get());
	}

	/** It would wait for itself. */
	@Test
	void featureWhichUsesItsOwnTargetGetsAnError() {
		client = builder().build();
		AtomicReference<Throwable> result = new AtomicReference<>();
		AtomicReference<WebTarget> own = new AtomicReference<>();
		handler = (socket, head) -> send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
		Feature feature = context -> {
			try {
				own.get().request().get().close();
			} catch (RuntimeException e) {
				result.set(e);
			}
			return true;
		};
		own.set(client.target(base()).register(feature));
		own.get().request().get().close();
		assertTrue(result.get() instanceof IllegalStateException, String.valueOf(result.get()));
	}
}
