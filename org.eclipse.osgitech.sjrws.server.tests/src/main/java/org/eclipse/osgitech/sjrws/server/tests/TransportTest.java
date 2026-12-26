/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.Router;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport.Connector;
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
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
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

		@GET
		public String get(@QueryParam("n") int n, @Context UriInfo uri) {
			return n + uri.getRequestUri().getScheme();
		}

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
		@Path("wait")
		public String waiting() throws InterruptedException {
			entered.countDown();
			release.await(20, TimeUnit.SECONDS);
			return "done";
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
				return Set.of(service);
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
}
