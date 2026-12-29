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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.server.ApplicationHandler;
import org.gecko.sjrws.server.Router;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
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
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Thousands of requests must not leave anything behind: what one request keeps is small, and only shows
 * after many. The rounds after the first ones may not need more memory or threads than those.
 */
@Timeout(120)
class GrowthTest {

	private static final int ROUND = 1000;
	private static final int ROUNDS = 4;
	/** For all later rounds together, so 250 bytes for each request. A single forgotten header map is more. */
	private static final long ALLOWED_BYTES = 250L * ROUND * ROUNDS;

	@Path("/")
	public static class Service {

		final Semaphore broken = new Semaphore(0);

		@GET
		@Path("item/{id}")
		public String item(@PathParam("id") String id) {
			return id;
		}

		@POST
		public String echo(String body) {
			return body;
		}

		/** For clients which go away in the middle of their request. */
		@POST
		@Path("broken")
		public String broken(InputStream body) throws IOException {
			try {
				return "read " + body.readAllBytes().length;
			} finally {
				broken.release();
			}
		}

		@GET
		@Path("later")
		public void later(@Suspended AsyncResponse response) {
			CompletableFuture.runAsync(() -> response.resume("later"));
		}

		@GET
		@Path("events")
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public void events(@Context SseEventSink sink, @Context Sse sse) throws IOException {
			try (sink) {
				sink.send(sse.newEvent("one"));
			}
		}
	}

	private final Service service = new Service();
	private final Client client = ClientBuilder.newClient();
	private ServerTransport.Connector connector;

	@BeforeEach
	void start() throws IOException {
		Router router = new Router(ServerOptions.of(Map.of(ServerOptions.PORT, 0)));
		router.setApplications(List.of(ApplicationHandler.of(new Application() {

			@Override
			public Set<Object> getSingletons() {
				return Set.of(service);
			}
		}, "")));
		connector = ServiceLoader.load(ServerTransport.class).iterator().next().start(router, router.options());
	}

	@AfterEach
	void stop() {
		connector.stop(1);
		client.close();
	}

	@Test
	void manyRequestsLeaveNothingBehind() throws Exception {
		// classes, caches and pools reach their size
		round(0);
		round(1);
		long memory = usedMemory();
		int threads = ManagementFactory.getThreadMXBean().getThreadCount();
		for (int i = 0; i < ROUNDS; i++) {
			round(2 + i);
		}
		long grown = usedMemory() - memory;
		assertTrue(grown < ALLOWED_BYTES, () -> ROUND * ROUNDS + " requests left " + grown + " bytes");
		int now = ManagementFactory.getThreadMXBean().getThreadCount();
		assertTrue(now <= threads + 8, () -> "threads before " + threads + ", after " + now);
	}

	/** Every kind of request, each with values which were never seen before. */
	private void round(int number) throws Exception {
		WebTarget target = client.target("http://localhost:" + connector.port());
		for (int i = 0; i < ROUND; i += 8) {
			String id = number + "-" + i;
			for (int n = 0; n < 3; n++) {
				assertEquals(id, target.path("item/" + id).queryParam("q" + id, n).request().header("X-" + id, id).get(String.class));
			}
			assertEquals(id, target.request().post(Entity.text(id), String.class));
			assertEquals("later", target.path("later").request().get(String.class));
			assertTrue(target.path("events").request().get(String.class).contains("one"));
			try (Response missing = target.path("missing/" + id).request().get()) {
				assertEquals(404, missing.getStatus());
			}
			// a client which goes away in the middle of its request
			try (Socket socket = new Socket("localhost", connector.port())) {
				socket.getOutputStream().write(("POST /broken HTTP/1.1\r\nHost: localhost:" + connector.port()
						+ "\r\nContent-Type: text/plain\r\nContent-Length: 100\r\n\r\nbegin").getBytes(StandardCharsets.US_ASCII));
			}
			assertTrue(service.broken.tryAcquire(10, TimeUnit.SECONDS), "the server did not notice that the client is gone");
		}
	}

	/** The smallest value of some collections, since requests which are just ending still hold something. */
	private static long usedMemory() throws InterruptedException {
		long least = Long.MAX_VALUE;
		for (int i = 0; i < 8; i++) {
			System.gc();
			Thread.sleep(100);
			least = Math.min(least, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
		}
		return least;
	}
}
