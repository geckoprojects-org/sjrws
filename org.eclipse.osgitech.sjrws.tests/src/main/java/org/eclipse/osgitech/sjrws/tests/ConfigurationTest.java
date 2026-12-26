/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.tests;

import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.RESOURCE;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpResponse;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.tests.Resources.Events;
import org.eclipse.osgitech.sjrws.tests.Resources.Hello;
import org.eclipse.osgitech.sjrws.tests.Resources.Prefix;
import org.eclipse.osgitech.sjrws.tests.Resources.Stubborn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.junit5.context.BundleContextExtension;
import org.osgi.test.junit5.service.ServiceExtension;

import jakarta.ws.rs.ext.WriterInterceptor;

/** The server follows its configuration while the framework is running. */
@ExtendWith({ BundleContextExtension.class, ServiceExtension.class })
class ConfigurationTest {

	private static final String PID = "org.eclipse.osgitech.sjrws.whiteboard";
	/** Not used by anything else on this machine. */
	private static final int PORT = 22410;

	@InjectBundleContext
	BundleContext context;
	@InjectService
	ConfigurationAdmin configurations;

	private WhiteboardFixture whiteboard;

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
	}

	@AfterEach
	void close() throws IOException, InterruptedException {
		// the change is applied later: without waiting for it, the server is replaced under the next test
		String mark = Long.toString(System.nanoTime());
		configure(Map.of("sjrws.port", 0, "test.mark", mark));
		await(() -> {
			ServiceReference<?> current = whiteboard.reference();
			return current != null && mark.equals(current.getProperty("test.mark"));
		});
		whiteboard.close();
		// the next test needs the server
		new WhiteboardFixture(context).close();
	}

	private void configure(Map<String, Object> properties) throws IOException {
		configurations.getConfiguration(PID, "?").update(new Hashtable<>(properties));
	}

	/** The port of a servlet container stays open, the others are closed. */
	private static boolean isAvailable(URI resource) throws IOException {
		HttpURLConnection connection = (HttpURLConnection) resource.toURL().openConnection();
		try {
			return connection.getResponseCode() != 404;
		} catch (ConnectException e) {
			return false;
		} finally {
			connection.disconnect();
		}
	}

	@Test
	void serverOnlyExistsWithConfiguration() throws Exception {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		URI endpoint = URI.create(whiteboard.endpoint());
		configurations.getConfiguration(PID, "?").delete();
		await(() -> whiteboard.runtime() == null);
		assertFalse(isAvailable(endpoint.resolve("hello")));
		configure(Map.of("sjrws.port", 0));
		// the runtime is announced before its applications are routed
		await(() -> whiteboard.runtime() != null && whiteboard.status("hello") == 200);
		assertEquals("a", whiteboard.get("hello").body());
	}

	@Test
	void changesAreAppliedAndInvalidOnesAreIgnored() throws Exception {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		configure(Map.of("sjrws.port", 0, "sjrws.context.path", "/api"));
		await(() -> whiteboard.endpoint().endsWith("/api/"));
		assertEquals("a", whiteboard.get("hello").body());
		long before = whiteboard.changeCount();
		configure(Map.of("sjrws.port", "none", "sjrws.context.path", "/other"));
		// something that is processed after the change
		whiteboard.add(Hello.class, new Hello("b"), Map.of("osgi.jakartars.resource", true, "osgi.jakartars.name", "b"));
		await(() -> whiteboard.changeCount() > before);
		assertEquals("a", whiteboard.get("hello").body());
	}

	/** Properties which are only there to select the whiteboard have nothing to do with the server. */
	@Test
	void propertiesForTheRuntimeDoNotRestartTheServer() throws Exception {
		Events events = new Events();
		whiteboard.add(Events.class, events, RESOURCE);
		whiteboard.getAsync("events");
		events.entered.await();
		String endpoint = whiteboard.endpoint();
		for (String label : List.of("x", "y")) {
			configure(Map.of("sjrws.port", 0, "my.label", label, "my.list", new String[] { "a", "b" }));
			await(() -> label.equals(whiteboard.reference().getProperty("my.label")));
			assertEquals(endpoint, whiteboard.endpoint());
		}
		assertFalse(events.sink.isClosed());
	}

	/** One time limit for everything, however many services are in use. */
	@Test
	void stoppingDoesNotWaitForEachService() throws Exception {
		long before = whiteboard.changeCount();
		configure(Map.of("sjrws.port", 0, "sjrws.shutdown.timeout", 1));
		await(() -> whiteboard.changeCount() > before);
		Stubborn stubborn = new Stubborn();
		whiteboard.add(Stubborn.class, stubborn, RESOURCE);
		for (int i = 0; i < 4; i++) {
			whiteboard.add(WriterInterceptor.class, new Prefix("x"), Map.of("osgi.jakartars.extension", true, "osgi.jakartars.name", "p" + i));
		}
		CompletableFuture<HttpResponse<String>> response = whiteboard.getAsync("stubborn");
		stubborn.entered.await();
		Bundle bundle = whiteboard.reference().getBundle();
		try {
			long start = System.nanoTime();
			bundle.stop();
			long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
			assertTrue(seconds < 4, () -> "took " + seconds);
		} finally {
			stubborn.release = true;
			response.handle((r, e) -> null).get(5, TimeUnit.SECONDS);
			bundle.start();
			await(() -> whiteboard.runtime() != null);
		}
	}

	/** Often the previous process still has the port for a moment. */
	@Test
	void serverStartsAsSoonAsThePortIsFree() throws Exception {
		assumeFalse(hasBundle("org.eclipse.osgitech.sjrws.server.servlet"), "the container has the port");
		try (ServerSocket other = new ServerSocket(PORT, 1, InetAddress.getByName("127.0.0.1"))) {
			configure(Map.of("sjrws.host", "127.0.0.1", "sjrws.port", PORT));
			await(() -> whiteboard.runtime() == null);
		}
		// without any other event
		await(() -> whiteboard.runtime() != null);
		assertTrue(whiteboard.endpoint().contains(":" + PORT + "/"), whiteboard.endpoint());
	}

	private boolean hasBundle(String name) {
		for (Bundle bundle : context.getBundles()) {
			if (name.equals(bundle.getSymbolicName())) {
				return true;
			}
		}
		return false;
	}
}
