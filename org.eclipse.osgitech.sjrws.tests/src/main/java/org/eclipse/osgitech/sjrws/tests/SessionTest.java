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

import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.await;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;

/** Each application has its own sessions, unless it is configured differently. Only with a servlet container. */
@Timeout(20)
class SessionTest {

	private static final String PID = "org.eclipse.osgitech.sjrws.whiteboard";
	private static final String CONTEXTS = "org.osgi.service.servlet.context.ServletContextHelper";

	/** Returns the previous value. */
	@Path("session")
	public static class SessionResource {

		@GET
		public String get(@QueryParam("value") String value, @QueryParam("end") boolean end, @Context HttpServletRequest request) {
			HttpSession session = request.getSession();
			String previous = String.valueOf(session.getAttribute("a"));
			if (value != null) {
				session.setAttribute("a", value);
			}
			if (end) {
				session.invalidate();
			}
			return previous;
		}
	}

	/** An application with the resource. */
	public static class SessionApplication extends Application {

		@Override
		public Set<Class<?>> getClasses() {
			return Set.of(SessionResource.class);
		}
	}

	@InjectBundleContext
	BundleContext context;

	@InjectService
	ConfigurationAdmin configurations;

	private WhiteboardFixture whiteboard;
	private final HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
	}

	@AfterEach
	void close() throws Exception {
		whiteboard.close();
		browser.close();
	}

	private ServiceRegistration<Application> add(String base) {
		return whiteboard.add(Application.class, new SessionApplication(), with(Map.of(), "osgi.jakartars.application.base", base));
	}

	private String get(String path) {
		try {
			HttpResponse<String> response = browser
					.send(HttpRequest.newBuilder(URI.create(whiteboard.endpoint() + path)).build(), BodyHandlers.ofString());
			assertEquals(200, response.statusCode(), path);
			return response.body();
		} catch (IOException e) {
			throw new IllegalStateException(e);
		} catch (InterruptedException e) {
			throw new AssertionError(e);
		}
	}

	private long contexts() {
		try {
			return context.getAllServiceReferences(CONTEXTS, "(osgi.http.whiteboard.context.name=sjrws.*)") instanceof Object[] all
					? all.length
					: 0;
		} catch (InvalidSyntaxException e) {
			throw new AssertionError(e);
		}
	}

	private void assumeServlet() {
		assumeTrue(List.of(context.getBundles()).stream().anyMatch(b -> b.getSymbolicName().endsWith("sjrws.server.servlet")),
				"needs a servlet container");
	}

	@Test
	void applicationsHaveTheirOwnSessions() {
		assumeServlet();
		add("/one");
		add("/one/inner");
		ServiceRegistration<Application> two = add("/two");
		assertEquals("null", get("one/session?value=1"));
		assertEquals("null", get("one/inner/session?value=2"));
		assertEquals("null", get("two/session?value=3"));
		assertEquals("1", get("one/session"));
		assertEquals("2", get("one/inner/session"));
		assertEquals("3", get("two/session?end=true"));
		assertEquals("1", get("one/session"), "only the session of the other application is ended");
		assertEquals("null", get("two/session"));
		assertEquals(3, contexts());
		two.unregister();
		await(() -> contexts() == 2);
		assertEquals(404, whiteboard.status("two/session"));
	}

	@Test
	void sessionsCanBeShared() throws Exception {
		assumeServlet();
		Configuration configuration = configurations.getConfiguration(PID, "?");
		Dictionary<String, Object> before = configuration.getProperties();
		Hashtable<String, Object> shared = new Hashtable<>(Map.of("sjrws.port", 0, "sjrws.session.shared", true));
		configuration.update(shared);
		try {
			add("/one");
			add("/two");
			await(() -> whiteboard.status("two/session") == 200 && contexts() == 0);
			get("one/session?value=1");
			assertEquals("1", get("two/session"));
			assertTrue(contexts() == 0);
		} finally {
			configuration.update(before);
		}
	}
}
