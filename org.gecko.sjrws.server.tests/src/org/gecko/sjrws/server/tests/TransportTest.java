/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.Principal;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManagerFactory;

import org.gecko.sjrws.server.ApplicationHandler;
import org.gecko.sjrws.server.Router;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.gecko.sjrws.server.transport.ServerTransport.Connector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.CompletionCallback;
import jakarta.ws.rs.container.ConnectionCallback;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.ext.WriterInterceptor;
import jakarta.ws.rs.ext.WriterInterceptorContext;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/** Options and resources of a transport. */
@Timeout(60)
public class TransportTest {

	private static final String PASSWORD = "changeit";

	/** Resource for the tests. */
	@Path("/")
	public static class Service {

		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);
		final AtomicInteger streamed = new AtomicInteger();
		final AtomicInteger answered = new AtomicInteger();
		final BlockingQueue<AsyncResponse> suspended = new LinkedBlockingQueue<>();
		final CountDownLatch gone = new CountDownLatch(1);
		final CountDownLatch completed = new CountDownLatch(1);
		final CompletableFuture<SseEventSink> sink = new CompletableFuture<>();
		volatile Sse sse;

		@GET
		public String get(@QueryParam("n") int n, @Context UriInfo uri) {
			answered.incrementAndGet();
			return n + uri.getRequestUri().getScheme();
		}

		final BlockingQueue<String> readingEnded = new LinkedBlockingQueue<>();

		@POST
		@Consumes(MediaType.APPLICATION_OCTET_STREAM)
		public byte[] echo(byte[] bytes) {
			return bytes;
		}

		@GET
		@Path("broken")
		public StreamingOutput broken() {
			return out -> {
				out.write(new byte[20_000]);
				throw new IOException("Broken on purpose");
			};
		}

		@GET
		@Path("text")
		@Produces(MediaType.TEXT_PLAIN)
		public String text() {
			return "\u20ac";
		}

		@GET
		@Path("events")
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public void events(@Context SseEventSink sink, @Context Sse sse) throws IOException {
			try (sink) {
				sink.send(sse.newEvent("x"));
			}
		}

		@GET
		@Path("early")
		public void early(@Suspended AsyncResponse response, @QueryParam("wait") boolean wait) throws InterruptedException {
			Thread other = Thread.startVirtualThread(() -> response.resume("early"));
			if (wait) {
				other.join();
			}
		}

		@GET
		@Path("stream")
		public StreamingOutput stream(@QueryParam("n") int n) {
			return out -> {
				streamed.incrementAndGet();
				byte[] bytes = new byte[1024];
				for (int i = 0; i < n; i += bytes.length) {
					out.write(bytes);
				}
			};
		}

		/** Takes its time. */
		@GET
		@Path("drops")
		public StreamingOutput drops() {
			return out -> {
				for (int i = 1; i <= 5; i++) {
					out.write('0' + i);
					out.flush();
					try {
						Thread.sleep(400);
					} catch (InterruptedException e) {
						throw new InterruptedIOException();
					}
				}
			};
		}

		/** Answered by the test. */
		@GET
		@Path("later")
		public void later(@Suspended AsyncResponse response) {
			response.register((ConnectionCallback) r -> gone.countDown());
			response.register((CompletionCallback) t -> completed.countDown());
			suspended.add(response);
		}

		/** A stream without events, which the test has to close. */
		@GET
		@Path("silence")
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public void silence(@Context SseEventSink events, @Context Sse sse) {
			this.sse = sse;
			sink.complete(events);
		}

		/** What the application learns about the client. */
		@GET
		@Path("who")
		public String who(@Context SecurityContext security, @Context ContainerRequestContext request,
				@Context SSLSession session) {
			Principal user = security.getUserPrincipal();
			X509Certificate[] chain = (X509Certificate[]) request.getProperty("jakarta.servlet.request.X509Certificate");
			String protocol;
			try {
				protocol = session.getProtocol();
			} catch (IllegalStateException e) {
				protocol = "no session";
			}
			return (user == null ? null : user.getName()) + "|" + security.getAuthenticationScheme() + "|" + security.isSecure()
					+ "|" + (chain == null ? null : chain[0].getSubjectX500Principal().getName()) + "|" + protocol;
		}

		/** Does not read its entity. */
		@POST
		@Path("ignored")
		@Consumes(MediaType.APPLICATION_OCTET_STREAM)
		public String ignored() {
			return "ignored";
		}

		@GET
		@Path("unchanged")
		public Response unchanged() {
			return Response.notModified().build();
		}

		@GET
		@Path("big")
		public byte[] big(@QueryParam("n") int n) {
			return new byte[n];
		}

		@POST
		@Path("length")
		@Consumes(MediaType.APPLICATION_OCTET_STREAM)
		public String length(byte[] bytes) {
			return "length " + bytes.length;
		}

		/** Suspended, and resumed at once by another thread. */
		@GET
		@Path("soon")
		public void soon(@Suspended AsyncResponse response) {
			Thread.startVirtualThread(() -> response.resume("soon"));
		}

		/** Tells how reading ended. */
		@POST
		@Path("interrupted")
		@Consumes(MediaType.APPLICATION_OCTET_STREAM)
		public String interrupted(InputStream entity) throws IOException {
			try {
				readingEnded.add("complete with " + entity.readAllBytes().length);
				return "complete";
			} catch (IOException e) {
				readingEnded.add("IOException");
				throw e;
			} catch (RuntimeException e) {
				readingEnded.add(e.toString());
				throw e;
			}
		}

		/** Closes its entity, as many readers do with the stream they parse. */
		@POST
		@Path("closing")
		@Consumes(MediaType.APPLICATION_OCTET_STREAM)
		public String closing(InputStream entity) throws IOException {
			try (entity) {
				return "length " + entity.readAllBytes().length;
			}
		}

		static final Response SHARED = Response.ok("shared").header("X-Shared", "1").build();

		/** The same object for every request, as applications do with constant answers. */
		@GET
		@Path("shared")
		public Response shared() {
			return SHARED;
		}

		@GET
		@Path("nothing")
		public void nothing() {
			answered.incrementAndGet();
		}

		@GET
		@Path("missing-class")
		public String missingClass() {
			throw new NoClassDefFoundError("thrown on purpose");
		}

		/** Its stream is wrapped by {@link FailingClose}. */
		@GET
		@Path("unclosable")
		public String unclosable() {
			return "unclosable";
		}

		@GET
		@Path("wait")
		public String waiting() throws InterruptedException {
			entered.countDown();
			release.await(20, TimeUnit.SECONDS);
			return "done";
		}
	}

	/** Shared by all requests, so its fields are proxies. */
	public static class Peer implements ContainerResponseFilter {

		@Context
		SSLSession session;

		@Context
		SecurityContext security;

		@Override
		public void filter(ContainerRequestContext request, ContainerResponseContext response) {
			if (security.isSecure()) {
				response.getHeaders().putSingle("X-Peer", peer(session));
			}
		}
	}

	/** Wraps the stream of one resource method with one which cannot be flushed or closed. */
	public static class FailingClose implements WriterInterceptor {

		@Context
		UriInfo uri;

		@Override
		public void aroundWriteTo(WriterInterceptorContext context) throws IOException {
			if (uri.getPath().endsWith("unclosable")) {
				context.setOutputStream(new FilterOutputStream(context.getOutputStream()) {

					@Override
					public void flush() throws IOException {
						throw new IOException("flush fails on purpose");
					}

					@Override
					public void close() throws IOException {
						throw new IOException("close fails on purpose");
					}
				});
			}
			context.proceed();
			context.getOutputStream().close();
		}
	}

	private static String peer(SSLSession session) {
		try {
			return session.getPeerPrincipal().getName();
		} catch (SSLPeerUnverifiedException e) {
			return "nobody";
		} catch (IllegalStateException e) {
			return "no session";
		}
	}

	@TempDir
	File folder;

	private final Service service = new Service();
	private Client client;
	private Connector connector;
	private boolean secure;

	@BeforeEach
	void open() {
		client = ClientBuilder.newClient();
	}

	@AfterEach
	void close() {
		client.close();
		if (connector != null) {
			connector.stop(0);
		}
	}

	@SuppressWarnings("deprecation")
	private void start(Object... properties) throws IOException {
		Map<String, Object> all = new HashMap<>();
		all.put(ServerOptions.PORT, 0);
		for (int i = 0; i < properties.length; i += 2) {
			all.put(properties[i].toString(), properties[i + 1]);
		}
		ServerTransport transport = ServiceLoader.load(ServerTransport.class).iterator().next();
		Router router = new Router(ServerOptions.of(all));
		router.setApplications(List.of(ApplicationHandler.of(new Application() {

			@Override
			public Set<Object> getSingletons() {
				return Set.of(service, new Peer(), new FailingClose());
			}
		}, "")));
		secure = router.options().tls() != null;
		connector = transport.start(router, router.options());
	}

	private WebTarget target(Client by) {
		return by.target(URI.create((secure ? "https" : "http") + "://localhost:" + connector.port() + "/"));
	}

	private static Set<Thread> platformThreads() {
		return new HashSet<>(Thread.getAllStackTraces().keySet());
	}

	/** The operating system needs up to some milliseconds. */
	private static void assertReleased(int port) throws Exception {
		for (int i = 0; i < 20; i++) {
			try (Socket socket = new Socket("localhost", port)) {
				Thread.sleep(50);
			} catch (ConnectException e) {
				return;
			} catch (SocketException e) {
				// just closing
			}
		}
		throw new AssertionError("Still listening at " + port);
	}

	@Test
	void stopReleasesThreadsAndPort() throws Exception {
		Set<Thread> before = platformThreads();
		for (int i = 0; i < 3; i++) {
			start();
			assertEquals("1http", target(client).queryParam("n", 1).request().get(String.class));
			int port = connector.port();
			connector.stop(1);
			assertReleased(port);
			connector = null;
		}
		client.close();
		assertEquals(List.of(), SjrwsThreads.left("sjrws"));
		Set<Thread> left = Set.of();
		for (int i = 0; i < 100; i++) {
			left = platformThreads();
			left.removeAll(before);
			// shared by the whole virtual machine and not started by a server
			left.removeIf(t -> !t.isAlive() || t.getName().matches(
					"(ForkJoinPool|HttpClient|VirtualThread|Cleaner|Common-Cleaner|Read-Poller|Write-Poller|globalEventExecutor|Scheduler-).*"));
			if (left.isEmpty()) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("Still running: " + left);
	}

	@Test
	void runningRequestIsCompletedBeforeStop() throws Exception {
		start();
		CompletableFuture<String> response = CompletableFuture
				.supplyAsync(() -> target(client).path("wait").request().get(String.class));
		service.entered.await();
		CompletableFuture<Void> stop = CompletableFuture.runAsync(() -> connector.stop(10));
		Thread.sleep(200);
		assertFalse(stop.isDone());
		service.release.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS));
		stop.get(10, TimeUnit.SECONDS);
		connector = null;
	}

	@Test
	void tooManyRequestsAreRejected() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1);
		CompletableFuture<String> response = CompletableFuture
				.supplyAsync(() -> target(client).path("wait").request().get(String.class));
		service.entered.await();
		Response rejected = target(client).request().get();
		assertEquals(503, rejected.getStatus());
		assertEquals("1", rejected.getHeaderString("Retry-After"));
		service.release.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS));
		assertEquals(200, target(client).request().get().getStatus());
	}

	@Test
	void parallelRequestsAreNotMixedUp() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1000);
		List<CompletableFuture<Void>> all = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			int seed = i;
			all.add(CompletableFuture.runAsync(() -> {
				for (int n = 0; n < 25; n++) {
					int value = seed * 1000 + n;
					assertEquals(value + "http", target(client).queryParam("n", value).request().get(String.class));
				}
			}, Thread::startVirtualThread));
		}
		CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
	}

	/** The body is never read, but the connection has to stay usable. */
	@Test
	void unreadBodiesDoNotBlockTheConnection() throws Exception {
		start();
		for (int i = 0; i < 300; i++) {
			assertEquals(415, target(client).request().post(Entity.json("{}")).getStatus());
		}
	}

	/** The transport must not add anything, and especially no wrong charset. */
	@Test
	void contentTypeIsNotChanged() throws Exception {
		start();
		assertEquals("text/plain", target(client).path("text").request().get().getHeaderString("Content-Type"));
	}

	/** The response can be complete before the resource method returns. */
	@Test
	void earlyAsynchronousResponses() throws Exception {
		start();
		for (int i = 0; i < 100; i++) {
			assertEquals("data: x\n\n", target(client).path("events").request().get(String.class));
			assertEquals("early", target(client).path("early").request().get(String.class));
			assertEquals("early", target(client).path("early").queryParam("wait", true).request().get(String.class));
		}
	}

	/** An aborted response must not count as an open connection for ever. */
	@Test
	void abortedResponsesReleaseTheirConnection() throws Exception {
		start();
		for (int i = 0; i < 2 * ServerOptions.of(Map.of()).maxConnections(); i++) {
			assertThrows(ProcessingException.class, () -> target(client).path("broken").request().get(byte[].class));
		}
		assertEquals(200, target(client).request().get().getStatus());
	}

	/**
	 * Clients may keep as many connections as the server allows and use each of them again. A server which
	 * closes some of them between two requests, without saying so, makes the next request of the client fail.
	 */
	@Test
	void everyAllowedConnectionCanBeUsedAgain() throws Exception {
		start();
		int count = ServerOptions.of(Map.of()).maxConnections() - 8;
		List<Socket> sockets = new ArrayList<>();
		try {
			for (int i = 0; i < count; i++) {
				sockets.add(connect());
			}
			for (int round = 0; round < 3; round++) {
				for (Socket socket : sockets) {
					send(socket, "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n");
				}
				int closed = 0;
				for (Socket socket : sockets) {
					Reply reply = reply(socket);
					if (reply == null) {
						closed++;
					} else {
						assertEquals(200, reply.status());
						assertEquals(null, reply.headers().get("connection"));
					}
				}
				assertEquals(0, closed, "connections closed by the server in round " + round + " of " + count);
			}
		} finally {
			for (Socket socket : sockets) {
				socket.close();
			}
		}
	}

	/**
	 * A client which announces its entity with Expect: 100-continue is told to send it, and the connection can be
	 * used again. Nothing of such a request may be taken for a second one.
	 */
	@Test
	void expectContinueOnAReusedConnection() throws Exception {
		start();
		try (Socket socket = connect()) {
			for (int round = 0; round < 3; round++) {
				send(socket, "POST /length HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n"
						+ "Content-Length: 5\r\nExpect: 100-continue\r\n\r\n");
				assertEquals("HTTP/1.1 100 Continue", line(socket.getInputStream()), "round " + round);
				// the server of the JDK adds a header to it
				for (String header = line(socket.getInputStream()); !header.isEmpty(); header = line(socket.getInputStream())) {
					assertTrue(header.toLowerCase().startsWith("content-length: 0") || header.toLowerCase().startsWith("date:"), header);
				}
				send(socket, "12345");
				Reply reply = reply(socket);
				assertEquals(200, reply.status());
				assertEquals("length 5", new String(reply.body(), StandardCharsets.UTF_8));
			}
			send(socket, "GET /?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
			assertEquals("7http", new String(reply(socket).body(), StandardCharsets.UTF_8));
			assertEquals(1, service.answered.get());
		}
	}

	/** The client sends nothing without being asked to, so the server must not wait for the entity after its response. */
	@Test
	void expectedEntityIsNotAwaitedAfterTheResponse() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1, ServerOptions.REQUEST_TIMEOUT, 60);
		assumeFalse(connector.getClass().getName().contains(".jdk."), "the server of the JDK always asks for the entity");
		try (Socket waiting = connect()) {
			send(waiting, "POST /ignored HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n"
					+ "Content-Length: 5\r\nExpect: 100-continue\r\n\r\n");
			assertEquals(200, reply(waiting).status());
			// while the first request is not over, every other one is rejected
			long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			int status = 503;
			while (status == 503 && System.nanoTime() < end) {
				try (Response response = target(client).path("unchanged").request().get()) {
					status = response.getStatus();
				}
			}
			assertEquals(304, status);
		}
	}

	/** For example if a class is missing. Nobody must wait for a response which does not come. */
	@Test
	void errorInTheApplicationEndsTheRequest() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1);
		for (int i = 0; i < 3; i++) {
			try (Socket socket = connect()) {
				send(socket, "GET /missing-class HTTP/1.1\r\n" + HOST + "\r\n");
				socket.setSoTimeout(5000);
				assertEquals(500, reply(socket).status());
			}
		}
	}

	/** An application may return the same response object for every request, also at the same time. */
	@Test
	void sameResponseObjectForManyRequests() throws Exception {
		start();
		Queue<String> wrong = new ConcurrentLinkedQueue<>();
		List<Thread> callers = new ArrayList<>();
		for (int i = 0; i < 16; i++) {
			callers.add(Thread.startVirtualThread(() -> {
				for (int n = 0; n < 50; n++) {
					try (Response response = target(client).path("shared").request().get()) {
						String seen = response.getStatus() + " " + response.getHeaders().get("X-Shared") + " "
								+ response.getHeaders().get("Content-Type") + " " + response.readEntity(String.class);
						if (!seen.equals("200 [1] [text/plain] shared")) {
							wrong.add(seen);
						}
					} catch (RuntimeException e) {
						wrong.add(e.toString());
					}
				}
			}));
		}
		for (Thread caller : callers) {
			caller.join();
		}
		assertEquals(List.of(), List.copyOf(wrong));
		assertEquals(List.of("1"), Service.SHARED.getHeaders().get("X-Shared"));
		assertEquals(1, Service.SHARED.getHeaders().size(), () -> "the response of the application was changed: " + Service.SHARED.getHeaders());
	}

	/** A response without an entity for a client which wants the connection closed: complete, and then the end. */
	@Test
	void emptyResponseWithConnectionClose() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "GET /nothing HTTP/1.1\r\n" + HOST + "Connection: close\r\n\r\n");
			Reply reply = reply(socket);
			assertEquals(204, reply.status());
			assertEquals(0, reply.body().length);
			assertEquals(-1, socket.getInputStream().read(), "the connection stays open");
		}
		assertEquals(1, service.answered.get());
	}

	/**
	 * An interceptor wraps the stream with one whose flush and close fail. The client gets an answer or loses its
	 * connection, and the server loses nothing: more such requests than it has connections, and it still answers.
	 */
	@Test
	void failingCloseOfAWrappedStreamReleasesTheRequest() throws Exception {
		start();
		Map<String, Integer> outcomes = new HashMap<>();
		for (int i = 0; i < ServerOptions.of(Map.of()).maxConnections() + 20; i++) {
			String outcome;
			try (Response response = target(client).path("unclosable").request().get()) {
				outcome = String.valueOf(response.getStatus());
				response.readEntity(String.class);
			} catch (ProcessingException e) {
				outcome = "connection lost";
			}
			outcomes.merge(outcome, 1, Integer::sum);
		}
		assertEquals("0http", target(client).request().get(String.class), () -> "after " + outcomes);
		assertEquals(1, outcomes.size(), () -> "the same request has to end the same way each time: " + outcomes);
		assertTrue(outcomes.containsKey("500") || outcomes.containsKey("connection lost"), () -> "the failure was hidden: " + outcomes);
	}

	@Test
	void bodiesOfAnySize() throws Exception {
		start();
		for (int size : new int[] { 0, 1, 4095, 4096, 4097, 8192, 100_000, 1024 * 1024 }) {
			byte[] bytes = new byte[size];
			for (int i = 0; i < size; i++) {
				bytes[i] = (byte) (i * 31);
			}
			Response response = target(client).request().post(Entity.entity(bytes, MediaType.APPLICATION_OCTET_STREAM));
			assertEquals(200, response.getStatus(), () -> "size " + size);
			assertArrayEquals(bytes, response.readEntity(byte[].class));
		}
	}

	private File keyStore(String name) throws Exception {
		File file = new File(folder, name + ".p12");
		Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/keytool").getPath(), "-genkeypair",
				"-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=" + name, "-ext", "SAN=dns:localhost",
				"-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", PASSWORD).redirectErrorStream(true).start();
		process.getInputStream().readAllBytes();
		assertEquals(0, process.waitFor());
		return file;
	}

	private static KeyStore load(File file) throws Exception {
		KeyStore store = KeyStore.getInstance("PKCS12");
		try (InputStream in = new FileInputStream(file)) {
			store.load(in, PASSWORD.toCharArray());
		}
		return store;
	}

	/** A store with the certificate, but without the key. */
	private static KeyStore trust(File file) throws Exception {
		KeyStore source = load(file);
		KeyStore result = KeyStore.getInstance("PKCS12");
		result.load(null, null);
		String alias = source.aliases().nextElement();
		result.setCertificateEntry(alias, source.getCertificate(alias));
		return result;
	}

	private boolean isServletContainer() {
		return ServiceLoader.load(ServerTransport.class).iterator().next().getClass().getName().contains("Servlet");
	}

	@Test
	void tls() throws Exception {
		assumeTrue(!isServletContainer(), "TLS is a matter of the container");
		File server = keyStore("server");
		start("sjrws.tls.keystore", server.toString(), "sjrws.tls.keystore.password", PASSWORD);
		assertThrows(ProcessingException.class, () -> target(client).request().get(), "must not trust an unknown certificate");
		try (Client trusting = ClientBuilder.newBuilder().trustStore(trust(server)).build()) {
			Response response = target(trusting).queryParam("n", 1).request().get();
			assertEquals("1https", response.readEntity(String.class));
			assertTrue(response.getHeaderString("Strict-Transport-Security").contains("max-age"));
		}
	}

	@Test
	void clientCertificate() throws Exception {
		assumeTrue(!isServletContainer(), "TLS is a matter of the container");
		File server = keyStore("server");
		File user = keyStore("user");
		File trusted = new File(folder, "trust.p12");
		try (OutputStream out = new FileOutputStream(trusted)) {
			trust(user).store(out, PASSWORD.toCharArray());
		}
		start("sjrws.tls.keystore", server.toString(), "sjrws.tls.keystore.password", PASSWORD, "sjrws.tls.truststore",
				trusted.toString(), "sjrws.tls.truststore.password", PASSWORD, "sjrws.tls.client.auth", "mandatory");
		try (Client anonymous = ClientBuilder.newBuilder().trustStore(trust(server)).build();
				Client known = ClientBuilder.newBuilder().trustStore(trust(server)).keyStore(load(user), PASSWORD.toCharArray())
						.build()) {
			assertThrows(ProcessingException.class, () -> target(anonymous).request().get());
			assertEquals(200, target(known).request().get().getStatus());
		}
	}

	/** A server which verifies the certificate of a client has to tell the application who it is. */
	@Test
	void clientCertificateIsKnownToTheApplication() throws Exception {
		File server = keyStore("server");
		File user = keyStore("user");
		File trusted = new File(folder, "trust.p12");
		try (OutputStream out = new FileOutputStream(trusted)) {
			trust(user).store(out, PASSWORD.toCharArray());
		}
		start("sjrws.tls.keystore", server.toString(), "sjrws.tls.keystore.password", PASSWORD, "sjrws.tls.truststore",
				trusted.toString(), "sjrws.tls.truststore.password", PASSWORD, "sjrws.tls.client.auth", "optional");
		try (Client anonymous = ClientBuilder.newBuilder().trustStore(trust(server)).build();
				Client known = ClientBuilder.newBuilder().trustStore(trust(server)).keyStore(load(user), PASSWORD.toCharArray())
						.build()) {
			// the servlet API knows the certificates, but not the session
			boolean session = !isServletContainer();
			Response named = target(known).path("who").request().get();
			assertEquals("CN=user|CLIENT_CERT|true|CN=user|" + (session ? "TLSv1.3" : "no session"), named.readEntity(String.class));
			assertEquals(session ? "CN=user" : "no session", named.getHeaderString("X-Peer"));
			Response unnamed = target(anonymous).path("who").request().get();
			assertEquals("null|null|true|null|" + (session ? "TLSv1.3" : "no session"), unnamed.readEntity(String.class));
			assertEquals(session ? "nobody" : "no session", unnamed.getHeaderString("X-Peer"));
		}
	}

	@Test
	void noClientCertificateWithoutTls() throws Exception {
		start();
		Response response = target(client).path("who").request().get();
		assertEquals("null|null|false|null|no session", response.readEntity(String.class));
		assertNull(response.getHeaderString("X-Peer"));
	}

	// what a client can do with a socket

	private static final String HOST = "Host: localhost\r\n";

	/** How long a test waits for something which has to happen. */
	private static final long PATIENCE_NANOS = TimeUnit.SECONDS.toNanos(15);

	/** A response as it was sent. The names of the headers are in lower case. */
	private record Reply(int status, Map<String, String> headers, byte[] body) {
	}

	private Socket connect() throws IOException {
		Socket socket = new Socket("localhost", connector.port());
		// a server which does not answer fails the test
		socket.setSoTimeout(10_000);
		return socket;
	}

	private static void send(Socket socket, String text) throws IOException {
		socket.getOutputStream().write(text.getBytes(StandardCharsets.ISO_8859_1));
		socket.getOutputStream().flush();
	}

	private static String line(InputStream in) throws IOException {
		ByteArrayOutputStream line = new ByteArrayOutputStream();
		for (int b = in.read(); b != '\n'; b = in.read()) {
			if (b < 0) {
				return line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
			}
			if (b != '\r') {
				line.write(b);
			}
		}
		return line.toString(StandardCharsets.ISO_8859_1);
	}

	/** @return the next response, {@code null} if the server closed the connection instead */
	private static Reply reply(Socket socket) throws IOException {
		return reply(socket, false);
	}

	/** @param head whether it is the response to a HEAD request, which has no body whatever its headers say */
	private static Reply reply(Socket socket, boolean head) throws IOException {
		InputStream in = socket.getInputStream();
		String status;
		try {
			status = line(in);
		} catch (SocketException e) {
			// closed with a reset
			return null;
		}
		if (status == null) {
			return null;
		}
		Map<String, String> headers = new HashMap<>();
		for (String line = line(in); line != null && !line.isEmpty(); line = line(in)) {
			int colon = line.indexOf(':');
			headers.put(line.substring(0, colon).toLowerCase(Locale.ROOT), line.substring(colon + 1).strip());
		}
		byte[] body;
		int code = Integer.parseInt(status.substring(9, 12));
		if (head || code == 204 || code == 304) {
			body = new byte[0];
		} else if (headers.containsKey("content-length")) {
			body = in.readNBytes(Integer.parseInt(headers.get("content-length")));
		} else if (headers.containsKey("transfer-encoding")) {
			ByteArrayOutputStream chunks = new ByteArrayOutputStream();
			for (int size = Integer.parseInt(line(in), 16); size > 0; size = Integer.parseInt(line(in), 16)) {
				chunks.write(in.readNBytes(size));
				line(in);
			}
			line(in);
			body = chunks.toByteArray();
		} else {
			body = in.readAllBytes();
		}
		return new Reply(code, headers, body);
	}

	/** @return the status of a simple request on a connection of its own, -1 if there is no answer */
	private int probe() {
		try (Socket socket = connect()) {
			socket.setSoTimeout(500);
			send(socket, "GET / HTTP/1.1\r\n" + HOST + "Connection: close\r\n\r\n");
			Reply reply = reply(socket);
			return reply == null ? -1 : reply.status();
		} catch (IOException | RuntimeException e) {
			return -1;
		}
	}

	/** A request with two lengths must not leave bytes behind which are taken for the next request (CWE-444). */
	@Test
	void ambiguousLengthClosesTheConnection() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "POST /length HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n"
					+ "Content-Length: 4\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\nGET /?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
			Reply first = reply(socket);
			assertEquals(400, first.status());
			assertNull(reply(socket), "the rest must not be processed as a request");
		}
	}

	/** Nobody knows where such a request ends, see RFC 9112, section 6.3. */
	@Test
	void unknownTransferCodingClosesTheConnection() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "POST /length HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n"
					+ "Transfer-Encoding: gzip\r\n\r\nGET /?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
			Reply first = reply(socket);
			assertTrue(first.status() == 400 || first.status() == 501, () -> "status " + first.status());
			assertNull(reply(socket), "the rest must not be processed as a request");
		}
	}

	/** The target is neither a path nor a URI, and a part of its query must not become the path. */
	@Test
	void targetWithoutASlashIsNotTakenApart() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "GET http://localhost/?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
			assertEquals(200, reply(socket).status(), "the absolute form is allowed");
		}
		try (Socket socket = connect()) {
			send(socket, "GET x?y://z/?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
			Reply reply = reply(socket);
			assertTrue(reply == null || reply.status() == 400 || reply.status() == 404, () -> "status " + reply.status());
		}
	}

	/**
	 * The same while the server is busy: the request is then answered before anybody has looked at its lengths,
	 * and a proxy which trusts the Content-Length has sent the rest as a part of it (CWE-444).
	 */
	@Test
	void ambiguousLengthClosesTheConnectionOfARejectedRequest() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1);
		String smuggled = "GET /?n=7 HTTP/1.1\r\n" + HOST + "\r\n";
		String ambiguous = "POST /length HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n"
				+ "Content-Length: " + (5 + smuggled.length()) + "\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n" + smuggled;
		CompletableFuture<String> busy = CompletableFuture
				.supplyAsync(() -> target(client).path("wait").request().get(String.class));
		service.entered.await();
		try (Socket plain = connect(); Socket socket = connect()) {
			// the set-up: a request with one length is rejected and its connection can be used again
			send(plain, "POST /length HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\nContent-Length: 4\r\n\r\nabcd");
			assertEquals(503, reply(plain).status());

			send(socket, ambiguous);
			Reply first = reply(socket);
			assertTrue(first.status() == 400 || first.status() == 503, () -> "status " + first.status());
			Reply second = reply(socket);
			assertNull(second, () -> "after " + first.status() + " with the headers " + first.headers()
					+ " the rest was processed as a request and answered with " + second.status());
		} finally {
			service.release.countDown();
			assertEquals("done", busy.get(10, TimeUnit.SECONDS));
		}
	}

	@Test
	void requestWithoutHostIsRejected() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "GET / HTTP/1.1\r\n\r\n");
			assertEquals(400, reply(socket).status());
		}
	}

	@Test
	void responsesHaveADate() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "GET / HTTP/1.1\r\n" + HOST + "\r\n");
			Reply reply = reply(socket);
			assertEquals(200, reply.status());
			assertTrue(reply.headers().get("date").endsWith("GMT"), () -> "Date: " + reply.headers().get("date"));
		}
	}

	/** HTTP/1.0 knows no chunks, the end of the connection is the end of such a response. */
	@Test
	void oldClientsGetNoChunks() throws Exception {
		start();
		for (String connection : List.of("", "Connection: keep-alive\r\n")) {
			try (Socket socket = connect()) {
				send(socket, "GET /stream?n=100000 HTTP/1.0\r\n" + HOST + connection + "\r\n");
				Reply reply = reply(socket);
				assertEquals(200, reply.status());
				assertNull(reply.headers().get("transfer-encoding"));
				assertEquals(100_352, reply.body().length);
			}
		}
	}

	/**
	 * The answer to HEAD has the headers of the answer to GET, but no body. A length which is not known
	 * must not be announced as 0, and the next response has to start where the client expects it.
	 */
	@Test
	void headHasNoBodyAndNoWrongLength() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "HEAD /?n=1 HTTP/1.1\r\n" + HOST + "\r\n");
			Reply known = reply(socket, true);
			assertEquals(200, known.status());
			assertEquals("5", known.headers().get("content-length"));
			send(socket, "HEAD /stream?n=100000 HTTP/1.1\r\n" + HOST + "\r\n");
			Reply unknown = reply(socket, true);
			assertEquals(200, unknown.status());
			assertNull(unknown.headers().get("content-length"), "the length is not known");
			assertEquals(0, service.streamed.get(), "the entity is not needed");
			send(socket, "GET /unchanged HTTP/1.1\r\n" + HOST + "\r\n");
			Reply unchanged = reply(socket);
			assertEquals(304, unchanged.status());
			assertNull(unchanged.headers().get("content-length"), "it would be the length of the entity which was not sent");
			send(socket, "GET /?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
			Reply next = reply(socket);
			assertEquals(200, next.status());
			assertEquals("7http", new String(next.body(), StandardCharsets.ISO_8859_1));
		}
	}

	@Test
	void headersOverTheLimitAreRejected() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "GET / HTTP/1.1\r\n" + HOST + "X-Large: " + "a".repeat(20_000) + "\r\n\r\n");
			assertEquals(200, reply(socket).status());
		}
		try (Socket socket = connect()) {
			try {
				send(socket, "GET / HTTP/1.1\r\n" + HOST + "X-Large: " + "a".repeat(40_000) + "\r\n\r\n");
			} catch (SocketException e) {
				// the server does not have to read all of it
			}
			Reply reply = reply(socket);
			assertTrue(reply == null || reply.status() >= 400, () -> "status " + reply.status());
		}
	}

	/**
	 * Sends the start of a request and then its rest in small pieces without an end.
	 *
	 * @return whether the server ended the connection
	 */
	private boolean trickle(String start, String piece) throws IOException {
		try (Socket socket = connect()) {
			send(socket, start);
			// the pause between two pieces
			socket.setSoTimeout(100);
			for (long begin = System.nanoTime(); System.nanoTime() - begin < PATIENCE_NANOS;) {
				try {
					send(socket, piece);
					if (socket.getInputStream().read() < 0) {
						return true;
					}
					// an answer like 408, the connection is closed after it
					socket.setSoTimeout(10_000);
					socket.getInputStream().readAllBytes();
					return true;
				} catch (SocketTimeoutException e) {
					// still accepted
				} catch (SocketException e) {
					return true;
				}
			}
			return false;
		}
	}

	/** A client must not keep a connection or a request by sending slowly. */
	@Test
	void slowRequestsAreEnded() throws Exception {
		assumeTrue(!isServletContainer(), "Timeouts are a matter of the container");
		start(ServerOptions.REQUEST_TIMEOUT, 1);
		assertTrue(trickle("GET / HTTP/1.1\r\n" + HOST, "X-A: b\r\n"), "slow headers");
		String post = "POST /length HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n";
		assertTrue(trickle(post + "Content-Length: 100000\r\n\r\n", "a"), "slow body");
		assertTrue(trickle(post + "Transfer-Encoding: chunked\r\n\r\n", "1\r\na\r\n"), "slow chunks");
		assertEquals(200, probe());
	}

	private void awaitStatus(int expected) {
		int status = probe();
		for (long begin = System.nanoTime(); status != expected && System.nanoTime() - begin < PATIENCE_NANOS;) {
			status = probe();
		}
		assertEquals(expected, status);
	}

	/** A client with small buffers which sends a request and reads nothing. */
	private Socket lazyClient(String request) throws IOException {
		Socket socket = new Socket();
		try {
			socket.setReceiveBufferSize(2048);
			socket.setSoTimeout(10_000);
			socket.connect(new InetSocketAddress("localhost", connector.port()));
			send(socket, request);
			return socket;
		} catch (IOException e) {
			socket.close();
			throw e;
		}
	}

	/** A client which does not read must not occupy a request for ever. */
	@Test
	void clientWhichDoesNotReadIsDisconnected() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1, ServerOptions.REQUEST_TIMEOUT, 1, ServerOptions.IDLE_TIMEOUT, 1);
		try (Socket socket = lazyClient("GET /stream?n=50000000 HTTP/1.1\r\n" + HOST + "\r\n")) {
			awaitStatus(200);
		}
	}

	/**
	 * Occupies the only request and reads some bytes again and again, which is never a pause long enough for a timeout.
	 *
	 * @return whether the server ended the request in time
	 */
	private boolean endsTheSlowReader(int seconds) throws Exception {
		try (Socket socket = lazyClient("GET /stream?n=500000000 HTTP/1.1\r\n" + HOST + "\r\n")) {
			Thread reader = Thread.startVirtualThread(() -> {
				byte[] some = new byte[4096];
				try {
					while (socket.getInputStream().read(some) >= 0) {
						Thread.sleep(40);
					}
				} catch (IOException | InterruptedException e) {
					// ended by the server or by the test
				}
			});
			try {
				while (service.streamed.get() == 0) {
					Thread.sleep(5);
				}
				// the client still gets what the system has buffered, so only another request shows the end
				for (long begin = System.nanoTime(); System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(seconds);) {
					if (probe() == 200) {
						return true;
					}
				}
				return false;
			} finally {
				reader.interrupt();
			}
		}
	}

	/** Each part of a response has to be taken in time, so reading a little again and again is not enough. */
	@Test
	void clientWhichReadsVerySlowlyIsDisconnected() throws Exception {
		assumeTrue(!isServletContainer(), "Timeouts are a matter of the container");
		start(ServerOptions.MAX_REQUESTS, 1, ServerOptions.REQUEST_TIMEOUT, 1, ServerOptions.IDLE_TIMEOUT, 1);
		assertTrue(endsTheSlowReader(15));
	}

	/** Only waiting for the client counts, and not what the application does between two parts. */
	@Test
	void slowApplicationIsNotEnded() throws Exception {
		start(ServerOptions.REQUEST_TIMEOUT, 1, ServerOptions.IDLE_TIMEOUT, 1);
		assertEquals("12345", target(client).path("drops").request().get(String.class));
	}

	/** @return the size of the body which arrives although the client has not read while it was sent */
	private int bufferedByTheSystem() throws IOException {
		try (Socket socket = lazyClient("GET /big?n=8000000 HTTP/1.1\r\n" + HOST + "Connection: close\r\n\r\n")) {
			// the only request which is possible is the one of this client, until the server gives up
			awaitStatus(200);
			InputStream in = socket.getInputStream();
			for (String line = line(in); line != null && !line.isEmpty();) {
				line = line(in);
			}
			int size = 0;
			try {
				for (int n = in.read(new byte[8192]); n >= 0; n = in.read(new byte[8192])) {
					size += n;
				}
			} catch (SocketException e) {
				// closed with a reset
			}
			return size;
		}
	}

	/**
	 * The response is complete for the server, but its end cannot be sent: it is a bit larger than what
	 * the operating system takes. The connection has to be closed nevertheless. A server which has
	 * closed it answers the next bytes with a reset, so that sending fails without reading anything.
	 */
	@Test
	void unsentEndOfAResponseDoesNotKeepTheConnection() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1, ServerOptions.REQUEST_TIMEOUT, 1, ServerOptions.IDLE_TIMEOUT, 1);
		int buffered = bufferedByTheSystem();
		connector.stop(0);
		start(ServerOptions.REQUEST_TIMEOUT, 1, ServerOptions.IDLE_TIMEOUT, 1);
		List<Socket> open = new ArrayList<>();
		try {
			for (int i = -2; i < 14; i++) {
				open.add(lazyClient("GET /big?n=" + Math.max(1, buffered + i * 4096) + " HTTP/1.1\r\n" + HOST
						+ "Connection: close\r\n\r\n"));
			}
			for (long begin = System.nanoTime(); !open.isEmpty() && System.nanoTime() - begin < PATIENCE_NANOS;) {
				Thread.sleep(20);
				for (Socket socket : List.copyOf(open)) {
					try {
						send(socket, "\r\n");
					} catch (IOException e) {
						socket.close();
						open.remove(socket);
					}
				}
			}
			assertEquals(0, open.size(), "connections which are still open");
		} finally {
			for (Socket socket : open) {
				socket.close();
			}
		}
	}

	/** Whether the server tells when a client closes a connection on which nothing is sent. */
	private boolean noticesClosedConnections() {
		return ServiceLoader.load(ServerTransport.class).iterator().next().getClass().getName().contains("Netty");
	}

	/** The place of a request is free a moment after its client has the response. */
	private Response whenAccepted(String path) throws InterruptedException {
		for (long begin = System.nanoTime();;) {
			Response response = target(client).path(path).request().get();
			if (response.getStatus() != 503) {
				return response;
			}
			response.close();
			assertTrue(System.nanoTime() - begin < PATIENCE_NANOS, "still rejected");
			Thread.sleep(10);
		}
	}

	/**
	 * Clients which wait for a long time need no thread. So they must not keep others from being served,
	 * but their number needs a limit as well.
	 */
	@Test
	void suspendedRequestsHaveALimitOfTheirOwn() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1, ServerOptions.MAX_SUSPENDED, 2);
		List<CompletableFuture<String>> waiting = new ArrayList<>();
		List<AsyncResponse> suspended = new ArrayList<>();
		for (int i = 0; i < 2; i++) {
			waiting.add(CompletableFuture.supplyAsync(() -> target(client).path("later").request().get(String.class)));
			suspended.add(service.suspended.poll(10, TimeUnit.SECONDS));
		}
		assertFalse(suspended.contains(null), "not suspended");
		assertEquals("1http", target(client).queryParam("n", 1).request().get(String.class));
		Response rejected = target(client).path("later").request().get();
		assertEquals(503, rejected.getStatus());
		assertEquals("1", rejected.getHeaderString("Retry-After"));
		assertEquals(503, target(client).path("silence").request().get().getStatus(), "an event stream counts as well");
		assertTrue(service.suspended.isEmpty(), "a rejected request must not reach the application");
		suspended.forEach(each -> each.resume("late"));
		for (CompletableFuture<String> each : waiting) {
			assertEquals("late", each.get(10, TimeUnit.SECONDS));
		}
		CompletableFuture<Response> again = CompletableFuture.supplyAsync(() -> {
			try {
				return whenAccepted("later");
			} catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		});
		service.suspended.poll(10, TimeUnit.SECONDS).resume("again");
		assertEquals("again", again.get(10, TimeUnit.SECONDS).readEntity(String.class));
	}

	/** Nothing else would end them, and their clients have to learn that this server is gone. */
	@Test
	void stopEndsSuspendedRequestsAndStreams() throws Exception {
		start();
		CompletableFuture<Response> later = CompletableFuture.supplyAsync(() -> target(client).path("later").request().get());
		AsyncResponse suspended = service.suspended.poll(10, TimeUnit.SECONDS);
		CompletableFuture<String> events = CompletableFuture
				.supplyAsync(() -> target(client).path("silence").request().get(String.class));
		SseEventSink sink = service.sink.get(10, TimeUnit.SECONDS);
		long begin = System.nanoTime();
		connector.stop(10);
		connector = null;
		assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(8), "waited for requests which nobody else ends");
		assertEquals(503, later.get(10, TimeUnit.SECONDS).getStatus());
		assertTrue(suspended.isCancelled());
		assertEquals("", events.get(10, TimeUnit.SECONDS));
		assertTrue(sink.isClosed());
	}

	/**
	 * A client which is gone must not keep a request for ever which waits for an answer of the
	 * application. A server which cannot notice it ends the request after a timeout.
	 */
	@Test
	void clientWhichLeavesASuspendedRequest() throws Exception {
		boolean noticed = noticesClosedConnections();
		start(ServerOptions.SUSPEND_TIMEOUT, noticed ? 600 : 1);
		AsyncResponse suspended;
		try (Socket socket = connect()) {
			send(socket, "GET /later HTTP/1.1\r\n" + HOST + "\r\n");
			suspended = service.suspended.poll(10, TimeUnit.SECONDS);
			assertTrue(suspended.isSuspended());
		}
		assertTrue(service.completed.await(15, TimeUnit.SECONDS), "the request is still suspended");
		assertFalse(suspended.isSuspended());
		if (noticed) {
			assertEquals(0, service.gone.getCount(), "the application is not told");
			assertFalse(suspended.resume("too late"));
		}
		assertEquals(200, probe());
	}

	/**
	 * A stream without events is never written, so a client which is gone would never be noticed. A
	 * server which cannot tell it is probed with comments.
	 */
	@Test
	void clientWhichLeavesAnEventStream() throws Exception {
		start(ServerOptions.IDLE_TIMEOUT, 1);
		SseEventSink sink;
		try (Socket socket = connect()) {
			send(socket, "GET /silence HTTP/1.1\r\n" + HOST + "\r\n");
			assertEquals("HTTP/1.1 200", line(socket.getInputStream()).substring(0, 12));
			sink = service.sink.get(10, TimeUnit.SECONDS);
			assertFalse(sink.isClosed());
		}
		for (long begin = System.nanoTime(); !sink.isClosed();) {
			assertTrue(System.nanoTime() - begin < PATIENCE_NANOS, "the stream is still open");
			Thread.sleep(20);
		}
	}

	/** A server which reads ahead to notice the end of the connection must not lose or reorder what it finds. */
	@Test
	void nextRequestWaitsForASuspendedOne() throws Exception {
		start();
		try (Socket socket = connect()) {
			send(socket, "GET /later HTTP/1.1\r\n" + HOST + "\r\nGET /?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
			AsyncResponse suspended = service.suspended.poll(10, TimeUnit.SECONDS);
			assertTrue(suspended.resume("late"));
			assertEquals("late", new String(reply(socket).body(), StandardCharsets.ISO_8859_1));
			assertEquals("7http", new String(reply(socket).body(), StandardCharsets.ISO_8859_1));
			send(socket, "GET /?n=8 HTTP/1.1\r\n" + HOST + "\r\n");
			assertEquals("8http", new String(reply(socket).body(), StandardCharsets.ISO_8859_1));
		}
	}

	/**
	 * A client uses its connection for the next request, unless the response says that it will be
	 * closed. So a server which does not read a body to its end has to announce that.
	 */
	@Test
	void connectionWithAnUnreadBodyIsUsableOrAnnouncedAsClosed() throws Exception {
		int limit = 200_000;
		start(ServerOptions.MAX_ENTITY_SIZE, limit);
		for (String path : List.of("/length", "/ignored")) {
			for (int size : List.of(1000, 150_000, 300_000, 6_000_000)) {
				for (boolean chunked : List.of(false, true)) {
					String request = "POST " + path + " HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n"
							+ (chunked ? "Transfer-Encoding: chunked" : "Content-Length: " + size) + "\r\n\r\n";
					String name = path + " with " + size + " bytes" + (chunked ? " in chunks" : "");
					try (Socket socket = connect()) {
						send(socket, request);
						Thread body = Thread.startVirtualThread(() -> {
							try {
								byte[] part = new byte[1000];
								for (int sent = 0; sent < size; sent += part.length) {
									int length = Math.min(part.length, size - sent);
									send(socket, chunked ? Integer.toHexString(length) + "\r\n" : "");
									socket.getOutputStream().write(part, 0, length);
									send(socket, chunked ? "\r\n" : "");
								}
								send(socket, chunked ? "0\r\n\r\n" : "");
							} catch (IOException e) {
								// the server does not want the rest
							}
						});
						Reply reply = reply(socket);
						// a length which is not announced is only noticed by reading
						boolean noticed = size > limit && (!chunked || path.equals("/length"));
						assertEquals(noticed ? 413 : 200, reply.status(), name);
						if ("close".equalsIgnoreCase(reply.headers().get("connection"))) {
							continue;
						}
						body.join();
						send(socket, "GET /?n=7 HTTP/1.1\r\n" + HOST + "\r\n");
						Reply next = reply(socket);
						assertTrue(next != null, "the connection was closed without notice after " + name);
						assertEquals("7http", new String(next.body(), StandardCharsets.ISO_8859_1), name);
					}
				}
			}
		}
	}

	/**
	 * A client which is still sending when its entity is rejected has to get the response. A server which
	 * closes a connection with unread data resets it, and what the client has not read by then is lost.
	 * So the client must be able to send all of its request, and see the end of the connection after it.
	 */
	@Test
	void clientWhichIsStillSendingGetsTheRejection() throws Exception {
		start(ServerOptions.MAX_ENTITY_SIZE, 1000);
		assertRejectionArrives(this::connect);
	}

	/** The end of the encrypted stream must not cost the client the response either. */
	@Test
	void clientWhichIsStillSendingGetsTheRejectionWithTls() throws Exception {
		assumeTrue(!isServletContainer(), "TLS is a matter of the container");
		File server = keyStore("server");
		start(ServerOptions.MAX_ENTITY_SIZE, 1000, "sjrws.tls.keystore", server.toString(), "sjrws.tls.keystore.password", PASSWORD);
		TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		trust.init(trust(server));
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(null, trust.getTrustManagers(), null);
		assertRejectionArrives(() -> {
			Socket socket = context.getSocketFactory().createSocket("localhost", connector.port());
			socket.setSoTimeout(10_000);
			return socket;
		});
	}

	private void assertRejectionArrives(Callable<Socket> connection) throws Exception {
		// much more than is skipped to keep the connection, and than the buffers of the sockets take:
		// the client cannot have sent everything when the server answers
		int size = 16 * 1024 * 1024;
		for (String path : List.of("/length", "/closing")) {
			for (boolean chunked : List.of(false, true)) {
				String name = path + (chunked ? " in chunks" : " with a length");
				try (Socket socket = connection.call()) {
					send(socket, "POST " + path + " HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n"
							+ (chunked ? "Transfer-Encoding: chunked" : "Content-Length: " + size) + "\r\n\r\n");
					// most clients do not look at the response before they have sent the request
					CompletableFuture<Void> body = CompletableFuture.runAsync(() -> {
						try {
							byte[] part = new byte[16 * 1024];
							for (int sent = 0; sent < size; sent += part.length) {
								sendPart(socket, part, chunked);
							}
							send(socket, chunked ? "0\r\n\r\n" : "");
						} catch (IOException e) {
							throw new UncheckedIOException(e);
						}
					}, Thread::startVirtualThread);
					Reply reply = reply(socket);
					assertTrue(reply != null, "no response for " + name);
					assertEquals(413, reply.status(), name);
					try {
						body.get(10, TimeUnit.SECONDS);
					} catch (ExecutionException e) {
						throw new AssertionError("the connection was reset while the client was sending " + name, e);
					}
					if (!"close".equalsIgnoreCase(reply.headers().get("connection"))) {
						send(socket, "GET /?n=7 HTTP/1.1\r\n" + HOST + "Connection: close\r\n\r\n");
						assertEquals("7http", new String(reply(socket).body(), StandardCharsets.ISO_8859_1), name);
					}
					try {
						assertEquals(-1, socket.getInputStream().read(), name);
					} catch (SocketException e) {
						throw new AssertionError("the connection was reset after " + name, e);
					} catch (SSLException e) {
						// closed without the notice of TLS, which is not what this test is about
					}
				}
			}
		}
	}

	/** A client cannot keep the server reading for ever what nobody wants: neither with many bytes nor with none. */
	@Test
	void restOfARejectedEntityIsOnlyReadWithinLimits() throws Exception {
		start(ServerOptions.MAX_ENTITY_SIZE, 1000, ServerOptions.REQUEST_TIMEOUT, 1, ServerOptions.IDLE_TIMEOUT, 1);
		String request = "POST /length HTTP/1.1\r\n" + HOST + "Content-Type: application/octet-stream\r\n";
		byte[] part = new byte[64 * 1024];
		try (Socket socket = connect()) {
			// more than any server drops, and than the buffers of the sockets take on top of it
			long size = 256L * 1024 * 1024;
			send(socket, request + "Content-Length: " + size + "\r\n\r\n");
			assertThrows(IOException.class, () -> {
				for (long sent = 0; sent < size; sent += part.length) {
					socket.getOutputStream().write(part);
				}
			}, "the server has read everything");
		}
		try (Socket socket = connect()) {
			send(socket, request + "Content-Length: " + 100 * part.length + "\r\n\r\n");
			socket.getOutputStream().write(part);
			long begin = System.nanoTime();
			// the response or not, but the end of the connection although the client is silent
			try {
				socket.getInputStream().readAllBytes();
			} catch (SocketException e) {
				// closed with a reset, there is nobody who could miss a response
			}
			assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(5), "the server waited for the rest of the request");
		}
	}

	private static void sendPart(Socket socket, byte[] part, boolean chunked) throws IOException {
		send(socket, chunked ? Integer.toHexString(part.length) + "\r\n" : "");
		socket.getOutputStream().write(part);
		send(socket, chunked ? "\r\n" : "");
	}

	/** Nothing is sent while a request is suspended, which is no reason to end it or its connection. */
	@Test
	void suspendedRequestOutlivesTheIdleTimeout() throws Exception {
		start(ServerOptions.IDLE_TIMEOUT, 1);
		CompletableFuture<String> response = CompletableFuture
				.supplyAsync(() -> target(client).path("later").request().get(String.class));
		AsyncResponse suspended = service.suspended.poll(10, TimeUnit.SECONDS);
		// twice the timeout, there is no event to wait for
		Thread.sleep(2000);
		assertEquals(1, service.gone.getCount(), "the client is still there");
		assertTrue(suspended.resume("late"));
		assertEquals("late", response.get(10, TimeUnit.SECONDS));
	}

	/** Also for a server which cannot close its port before the requests are complete. */
	@Test
	void noNewRequestsWhileStopping() throws Exception {
		start();
		CompletableFuture<String> response = CompletableFuture
				.supplyAsync(() -> target(client).path("wait").request().get(String.class));
		service.entered.await();
		CompletableFuture<Void> stop = CompletableFuture.runAsync(() -> connector.stop(10));
		for (long begin = System.nanoTime(); probe() == 200;) {
			assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(3), "still accepts requests");
		}
		service.release.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS));
		stop.get(10, TimeUnit.SECONDS);
		connector = null;
	}

	/**
	 * Many callers while the server stops: every request which reached the application gets its own complete response,
	 * every other one is refused or finds no connection, and none waits for an answer which never comes.
	 */
	@Test
	void everyRequestOfABurstIsAnsweredOrRefusedWhileStopping() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 1000);
		int callers = 32;
		AtomicInteger complete = new AtomicInteger();
		AtomicInteger refused = new AtomicInteger();
		AtomicLong slowest = new AtomicLong();
		Queue<String> wrong = new ConcurrentLinkedQueue<>();
		CountDownLatch running = new CountDownLatch(callers);
		AtomicBoolean stopped = new AtomicBoolean();
		List<CompletableFuture<Void>> all = new ArrayList<>();
		try (Client patient = ClientBuilder.newBuilder().readTimeout(20, TimeUnit.SECONDS).build()) {
			WebTarget target = target(patient);
			for (int i = 0; i < callers; i++) {
				int seed = i;
				all.add(CompletableFuture.runAsync(() -> {
					int afterStop = 0;
					for (int n = 0; afterStop < 3; n++) {
						if (n == 20) {
							running.countDown();
						}
						if (stopped.get()) {
							afterStop++;
						}
						int value = seed * 100_000 + n;
						long begin = System.nanoTime();
						try (Response response = target.queryParam("n", value).request().get()) {
							if (response.getStatus() == 200) {
								String body = response.readEntity(String.class);
								if (body.equals(value + "http")) {
									complete.incrementAndGet();
								} else {
									wrong.add(value + " got " + body);
								}
							} else if (response.getStatus() == 503) {
								refused.incrementAndGet();
							} else {
								wrong.add(value + " got status " + response.getStatus());
							}
						} catch (ProcessingException e) {
							refused.incrementAndGet();
						} finally {
							slowest.accumulateAndGet(System.nanoTime() - begin, Math::max);
						}
					}
				}, Thread::startVirtualThread));
			}
			assertTrue(running.await(20, TimeUnit.SECONDS), "the callers did not get going");
			connector.stop(10);
			stopped.set(true);
			connector = null;
			CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
		}
		assertEquals(List.of(), List.copyOf(wrong));
		assertTrue(slowest.get() < TimeUnit.SECONDS.toNanos(8),
				"a request waited " + TimeUnit.NANOSECONDS.toMillis(slowest.get()) + " ms for its answer");
		assertTrue(refused.get() >= callers, "every caller meets the stopped server");
		assertEquals(service.answered.get(), complete.get(),
				"responses of requests which the application answered were lost, refused: " + refused.get());
	}

	/** An application only expects an IOException, and not only for the first client which does that. */
	@Test
	void everyInterruptedUploadIsAnIOException() throws Exception {
		start();
		for (int i = 0; i < 3; i++) {
			try (Socket socket = new Socket("localhost", connector.port())) {
				socket.getOutputStream().write(("POST /interrupted HTTP/1.1\r\nHost: localhost:" + connector.port()
						+ "\r\nContent-Type: application/octet-stream\r\nContent-Length: 1000\r\n\r\nonly the begin")
						.getBytes(StandardCharsets.US_ASCII));
				socket.getOutputStream().flush();
				Thread.sleep(50);
			}
			assertEquals("IOException", service.readingEnded.poll(10, TimeUnit.SECONDS), "client " + i);
		}
	}

	/**
	 * A client may send its next requests before it has the response of a suspended one. Every request
	 * is answered, in their order, and none has to wait for a timeout.
	 */
	@Test
	void requestsBehindASuspendedOneAreAnswered() throws Exception {
		start();
		String head = " HTTP/1.1\r\nHost: localhost:" + connector.port() + "\r\n";
		for (int i = 0; i < 100; i++) {
			try (Socket socket = new Socket("localhost", connector.port())) {
				socket.setSoTimeout(5000);
				socket.getOutputStream().write(("GET /soon" + head + "\r\nGET /?n=1" + head + "\r\nGET /?n=2" + head
						+ "\r\nGET /?n=3" + head + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
				socket.getOutputStream().flush();
				String all = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
				int at = -1;
				for (String expected : List.of("soon", "1http", "2http", "3http")) {
					int next = all.indexOf(expected, at + 1);
					assertTrue(next > at, () -> expected + " is missing in " + all);
					at = next;
				}
			}
		}
	}

	/** The end of a request without a body must not be taken for the end of the next one, however the bytes arrive. */
	@Test
	void requestsWithAndWithoutBodyShareAConnection() throws Exception {
		start();
		String head = " HTTP/1.1\r\nHost: localhost:" + connector.port() + "\r\n";
		String type = "Content-Type: application/octet-stream\r\n";
		byte[] requests = ("GET /?n=1" + head + "\r\n"
				+ "POST /length" + head + type + "Content-Length: 12\r\n\r\nabcdefghijkl"
				+ "GET /soon" + head + "\r\n"
				+ "POST /length" + head + type + "Transfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n4\r\ndefg\r\n0\r\n\r\n"
				+ "GET /?n=2" + head + "Content-Length: 0\r\n\r\n"
				+ "POST /ignored" + head + type + "Content-Length: 5\r\n\r\nabcde"
				+ "GET /?n=3" + head + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
		for (int size : new int[] { requests.length, 50, 7, 1 }) {
			try (Socket socket = new Socket("localhost", connector.port())) {
				socket.setSoTimeout(5000);
				socket.setTcpNoDelay(true);
				for (int at = 0; at < requests.length; at += size) {
					socket.getOutputStream().write(requests, at, Math.min(size, requests.length - at));
				}
				String all = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
				int at = -1;
				for (String expected : List.of("1http", "length 12", "soon", "length 7", "2http", "ignored", "3http")) {
					int next = all.indexOf(expected, at + 1);
					assertTrue(next > at, () -> expected + " is missing in " + all + " for pieces of " + size);
					at = next;
				}
			}
		}
	}

	/** Nothing more comes from a client which is gone, so its request must not keep its place until a timeout. */
	@Test
	void interruptedUploadsLeaveTheirPlace() throws Exception {
		start(ServerOptions.MAX_REQUESTS, 2);
		for (int i = 0; i < 6; i++) {
			try (Socket socket = new Socket("localhost", connector.port())) {
				socket.getOutputStream().write(("POST /interrupted HTTP/1.1\r\nHost: localhost:" + connector.port()
						+ "\r\nContent-Type: application/octet-stream\r\nContent-Length: 1000\r\n\r\nonly the begin")
						.getBytes(StandardCharsets.US_ASCII));
				socket.getOutputStream().flush();
				Thread.sleep(20);
			}
			assertEquals("IOException", service.readingEnded.poll(10, TimeUnit.SECONDS), "client " + i);
			assertEquals("1http", target(client).queryParam("n", 1).request().get(String.class));
		}
	}
}
