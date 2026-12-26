/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Response;

/** The client alone, against the server of the JDK. */
public class ClientTest {

	private HttpServer server;
	private Client client;
	private WebTarget target;

	@BeforeEach
	void open() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.createContext("/", exchange -> {
			byte[] body = exchange.getRequestBody().readAllBytes();
			String path = exchange.getRequestURI().getPath();
			int status = 200;
			switch (path) {
			case "/redirect" -> {
				exchange.getResponseHeaders().set("Location", "/echo");
				status = 302;
			}
			case "/error" -> status = 500;
			case "/slow" -> sleep();
			case "/cookie" -> exchange.getResponseHeaders().set("Set-Cookie", "a=b");
			default -> {
				String cookie = exchange.getRequestHeaders().getFirst("Cookie");
				exchange.getResponseHeaders().set("X-Method", exchange.getRequestMethod());
				if (cookie != null) {
					exchange.getResponseHeaders().set("X-Cookie", cookie);
				}
			}
			}
			exchange.getResponseHeaders().set("Content-Type", "text/plain");
			exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		client = ClientBuilder.newBuilder().readTimeout(500, TimeUnit.MILLISECONDS).build();
		target = client.target("http://localhost:" + server.getAddress().getPort());
	}

	@AfterEach
	void close() {
		client.close();
		server.stop(0);
	}

	private static void sleep() {
		try {
			Thread.sleep(1500);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	@Test
	void sendsAndReceives() {
		assertEquals("grün", target.path("echo").request().post(Entity.text("grün"), String.class));
		assertEquals("PATCH", target.path("echo").request().method("PATCH", Entity.text("x")).getHeaderString("X-Method"));
	}

	@Test
	void errorsAreExceptions() {
		assertThrows(InternalServerErrorException.class, () -> target.path("error").request().get(String.class));
		assertEquals(500, target.path("error").request().get().getStatus());
	}

	@Test
	void redirectsAreNotFollowed() {
		assertEquals(302, target.path("redirect").request().get().getStatus());
	}

	@Test
	void cookiesAreNotStored() {
		target.path("cookie").request().get().close();
		assertNull(target.path("echo").request().get().getHeaderString("X-Cookie"));
		assertEquals("a=b", target.path("echo").request().cookie("a", "b").get().getHeaderString("X-Cookie").replace("$Version=1;", ""));
	}

	@Test
	void timeouts() {
		assertThrows(ProcessingException.class, () -> target.path("slow").request().get());
		ExecutionException e = assertThrows(ExecutionException.class, () -> target.path("slow").request().async().get().get());
		assertEquals(ProcessingException.class, e.getCause().getClass());
	}

	@Test
	void filtersCanAnswer() {
		ClientRequestFilter filter = context -> context.abortWith(Response.status(418).build());
		assertEquals(418, target.path("echo").register(filter).request().get().getStatus());
		assertEquals(200, target.path("echo").request().get().getStatus());
	}

	@Test
	void closedClientsCannotBeUsed() {
		client.close();
		assertThrows(IllegalStateException.class, () -> target.path("echo"));
	}

	@Test
	void unsafeOrWrongSettingsAreRejected() {
		assertThrows(UnsupportedOperationException.class,
				() -> ClientBuilder.newBuilder().hostnameVerifier((host, session) -> true));
		assertThrows(IllegalArgumentException.class,
				() -> ClientBuilder.newBuilder().property(ClientOptions.PROXY, "nowhere").build());
	}
}
