/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Response;

/** The servlet as an application puts it into a container itself. */
@Timeout(60)
class RestServletTest {

	@Path("/")
	public static class Service {

		final CountDownLatch suspended = new CountDownLatch(1);
		volatile AsyncResponse response;

		@GET
		public String get() {
			return "ok";
		}

		@GET
		@Path("later")
		public void later(@Suspended AsyncResponse response) {
			this.response = response;
			suspended.countDown();
		}
	}

	/** The container does not know suspended requests, they must not outlive the servlet. */
	@Test
	void destroyEndsSuspendedRequests() throws Exception {
		Service service = new Service();
		Server server = new Server();
		ServerConnector connector = new ServerConnector(server);
		connector.setHost("localhost");
		server.addConnector(connector);
		ServletContextHandler context = new ServletContextHandler("/");
		ServletHolder holder = new ServletHolder(new RestServlet(new Application() {

			@Override
			public Set<Object> getSingletons() {
				return Set.of(service);
			}
		}));
		holder.setAsyncSupported(true);
		context.addServlet(holder, "/*");
		server.setHandler(context);
		server.start();
		try (Client client = ClientBuilder.newClient()) {
			URI base = URI.create("http://localhost:" + connector.getLocalPort() + "/");
			assertEquals("ok", client.target(base).request().get(String.class));
			CompletableFuture<Response> later = CompletableFuture.supplyAsync(() -> client.target(base).path("later").request().get());
			assertTrue(service.suspended.await(10, TimeUnit.SECONDS));
			context.stop();
			for (long begin = System.nanoTime(); !service.response.isCancelled();) {
				assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(10), "the request is still suspended");
				Thread.sleep(10);
			}
			later.handle((response, failure) -> null).get(10, TimeUnit.SECONDS);
		} finally {
			server.stop();
		}
	}
}
