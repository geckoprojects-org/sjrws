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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sun.net.httpserver.HttpServer;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Response;

/** Thousands of requests and hundreds of clients must not leave anything behind. */
@Timeout(180)
public class GrowthTest {

	private static final int REQUESTS = 2000;
	private static final int CLIENTS = 60;
	private static final int ROUNDS = 4;

	private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
	private HttpServer server;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.setExecutor(threads);
		server.createContext("/", exchange -> {
			exchange.getRequestBody().readAllBytes();
			byte[] answer = exchange.getRequestURI().getPath().getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(answer.length % 2 == 0 ? 200 : 404, answer.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(answer);
			}
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
		threads.close();
	}

	private String base() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	/** One client for everything, as an application should use it. 250 bytes for each request are allowed. */
	@Test
	void manyRequestsLeaveNothingBehind() throws Exception {
		try (Client client = ClientBuilder.newClient()) {
			assertNoGrowth(number -> requests(client, number, REQUESTS), 250L * REQUESTS * ROUNDS);
		}
	}

	/** An application which creates a client for each task and closes it. 4 KB for each client are allowed. */
	@Test
	void manyClientsLeaveNothingBehind() throws Exception {
		assertNoGrowth(number -> {
			for (int i = 0; i < CLIENTS; i++) {
				try (Client client = ClientBuilder.newClient()) {
					requests(client, number, 2);
				}
			}
		}, 4096L * CLIENTS * ROUNDS);
	}

	private void requests(Client client, int number, int count) {
		WebTarget target = client.target(base());
		for (int i = 0; i < count; i += 2) {
			String path = "/r" + number + "-" + i;
			try (Response response = target.path(path).queryParam("q" + i, number).request().header("X-" + number + "-" + i, i).get()) {
				// also responses which nobody reads
				assertEquals(path.length() % 2 == 0 ? 200 : 404, response.getStatus());
			}
			try (Response response = target.path(path).request().post(Entity.text(path))) {
				assertEquals(path, response.readEntity(String.class));
			}
		}
	}

	private interface Round {
		void run(int number);
	}

	private static void assertNoGrowth(Round round, long allowed) throws InterruptedException {
		// classes, caches and pools reach their size
		round.run(0);
		round.run(1);
		long memory = usedMemory();
		int before = ManagementFactory.getThreadMXBean().getThreadCount();
		for (int i = 0; i < ROUNDS; i++) {
			round.run(2 + i);
		}
		long grown = usedMemory() - memory;
		assertTrue(grown < allowed, () -> ROUNDS + " rounds left " + grown + " bytes, allowed are " + allowed);
		int after = ManagementFactory.getThreadMXBean().getThreadCount();
		assertTrue(after <= before + 8, () -> "threads before " + before + ", after " + after);
	}

	/** The smallest value of some collections, since threads which are just ending still hold something. */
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
