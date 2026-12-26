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

import java.io.IOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Hashtable;
import java.util.Map;

import org.eclipse.osgitech.sjrws.tests.Resources.Hello;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.osgi.framework.BundleContext;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.junit5.context.BundleContextExtension;
import org.osgi.test.junit5.service.ServiceExtension;

/** The server follows its configuration while the framework is running. */
@ExtendWith({ BundleContextExtension.class, ServiceExtension.class })
class ConfigurationTest {

	private static final String PID = "org.eclipse.osgitech.sjrws.whiteboard";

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
		configure(Map.of("sjrws.port", 0));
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
		await(() -> whiteboard.runtime() != null);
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
}
