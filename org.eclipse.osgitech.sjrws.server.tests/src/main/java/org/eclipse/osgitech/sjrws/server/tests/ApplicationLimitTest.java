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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.Router;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;

/** An application can have a limit of its own for the requests which are processed at the same time. */
class ApplicationLimitTest {

	@Path("/")
	public static class Service {

		final CountDownLatch release = new CountDownLatch(1);
		final BlockingQueue<String> entered = new LinkedBlockingQueue<>();
		final BlockingQueue<AsyncResponse> suspended = new LinkedBlockingQueue<>();

		@GET
		@Path("hold")
		public String hold() throws InterruptedException {
			entered.add("hold");
			release.await(30, TimeUnit.SECONDS);
			return "held";
		}

		@GET
		@Path("quick")
		public String quick() {
			return "quick";
		}

		@GET
		@Path("later")
		public void later(@Suspended AsyncResponse response) {
			suspended.add(response);
		}
	}

	@ApplicationPath("limited")
	public static class Limited extends Application {

		private final Service service;
		private final Object limit;

		Limited(Service service, Object limit) {
			this.service = service;
			this.limit = limit;
		}

		@Override
		public Set<Object> getSingletons() {
			return Set.of(service);
		}

		@Override
		public Map<String, Object> getProperties() {
			return Map.of(ApplicationHandler.MAX_REQUESTS, limit);
		}
	}

	@ApplicationPath("free")
	public static class Free extends Application {

		private final Service service;

		Free(Service service) {
			this.service = service;
		}

		@Override
		public Set<Object> getSingletons() {
			return Set.of(service);
		}
	}

	private final Service limited = new Service();
	private final Service free = new Service();
	private final HttpClient client = HttpClient.newHttpClient();
	private ServerTransport.Connector connector;

	private void start(Object limit) throws IOException {
		Router router = new Router(ServerOptions.of(Map.of(ServerOptions.PORT, 0)));
		router.setApplications(
				List.of(ApplicationHandler.of(new Limited(limited, limit), ""), ApplicationHandler.of(new Free(free), "")));
		connector = ServiceLoader.load(ServerTransport.class).iterator().next().start(router, router.options());
	}

	@AfterEach
	void stop() {
		limited.release.countDown();
		free.release.countDown();
		if (connector != null) {
			connector.stop(1);
		}
		client.close();
	}

	private HttpResponse<String> get(String path) throws IOException, InterruptedException {
		return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + connector.port() + "/" + path)).build(),
				BodyHandlers.ofString());
	}

	private CompletableFuture<HttpResponse<String>> getLater(String path) {
		return client.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + connector.port() + "/" + path)).build(),
				BodyHandlers.ofString());
	}

	/** Slow requests of one application must not take the places of the server from the others. */
	@Test
	void requestsBeyondTheLimitOfTheApplicationAreRejected() throws Exception {
		start(2);
		List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
		for (int i = 0; i < 2; i++) {
			held.add(getLater("limited/hold"));
			assertNotNull(limited.entered.poll(10, TimeUnit.SECONDS), "not processed");
		}

		HttpResponse<String> rejected = get("limited/quick");
		assertEquals(503, rejected.statusCode());
		assertEquals("1", rejected.headers().firstValue("Retry-After").orElse(null));
		assertEquals("quick", get("free/quick").body(), "another application is not affected");

		limited.release.countDown();
		for (CompletableFuture<HttpResponse<String>> each : held) {
			assertEquals("held", each.get(10, TimeUnit.SECONDS).body());
		}
		// the place of a request is free a moment after its client has the response
		HttpResponse<String> again = get("limited/quick");
		for (long begin = System.nanoTime(); again.statusCode() == 503; again = get("limited/quick")) {
			assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(10), "still rejected");
			Thread.sleep(10);
		}
		assertEquals("quick", again.body());
	}

	/** Like the limit of the server: a request which waits without a thread needs no place. */
	@Test
	void suspendedRequestsDoNotCount() throws Exception {
		start("1");
		CompletableFuture<HttpResponse<String>> waiting = getLater("limited/later");
		AsyncResponse suspended = limited.suspended.poll(10, TimeUnit.SECONDS);
		assertNotNull(suspended, "not suspended");

		HttpResponse<String> other = get("limited/quick");
		for (long begin = System.nanoTime(); other.statusCode() == 503; other = get("limited/quick")) {
			assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(10), "still rejected");
			Thread.sleep(10);
		}
		assertEquals("quick", other.body());
		suspended.resume("late");
		assertEquals("late", waiting.get(10, TimeUnit.SECONDS).body());
	}

	/** A typing error must not remove the limit without anybody noticing. */
	@Test
	void invalidLimitIsRefused() {
		for (Object invalid : List.of("many", 0, -1, "2.5")) {
			IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
					() -> ApplicationHandler.of(new Limited(limited, invalid), ""), String.valueOf(invalid));
			assertTrue(failure.getMessage().contains(ApplicationHandler.MAX_REQUESTS), failure.getMessage());
		}
	}
}
