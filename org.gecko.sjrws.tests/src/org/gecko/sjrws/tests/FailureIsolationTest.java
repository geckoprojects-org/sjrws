/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.tests;

import static org.gecko.sjrws.tests.WhiteboardFixture.RESOURCE;
import static org.gecko.sjrws.tests.WhiteboardFixture.await;
import static org.gecko.sjrws.tests.WhiteboardFixture.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Collection;
import java.util.Hashtable;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.gecko.sjrws.client.runtime.ClientRuntimeDTO;
import org.gecko.sjrws.client.runtime.FailedClientDTO;
import org.gecko.sjrws.client.runtime.JakartarsClientRuntime;
import org.gecko.sjrws.tests.Resources.EmptyApplication;
import org.gecko.sjrws.tests.Resources.Hello;
import org.gecko.sjrws.tests.Resources.Other;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.Response;

/** One broken service or configuration must only fail itself, the whiteboards go on for all others. */
@Timeout(30)
class FailureIsolationTest {

	private static final String PID = "org.gecko.sjrws.client";
	private static final String CLIENT_SELECT = "osgi.jakartars.client.select";
	private static final String CLIENT_NAME = "osgi.jakartars.client.name";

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
	void close() throws Exception {
		whiteboard.close();
		Configuration[] all = configurations.listConfigurations("(service.factoryPid=" + PID + ")");
		if (all != null) {
			for (Configuration configuration : all) {
				configuration.delete();
			}
		}
		await(() -> clients("(!(" + CLIENT_NAME + "=.default))").isEmpty());
	}

	private Collection<ServiceReference<Client>> clients(String filter) {
		try {
			return context.getServiceReferences(Client.class, filter);
		} catch (InvalidSyntaxException e) {
			throw new AssertionError(e);
		}
	}

	private boolean exists(String name) {
		return !clients("(" + CLIENT_NAME + "=" + name + ")").isEmpty();
	}

	private void configure(String name, Object... properties) throws IOException {
		configurations.getFactoryConfiguration(PID, name, "?").update(new Hashtable<>(with(Map.of(), properties)));
	}

	private ClientRuntimeDTO state() {
		ServiceReference<JakartarsClientRuntime> reference = context.getServiceReference(JakartarsClientRuntime.class);
		assertNotNull(reference, "there is no JakartarsClientRuntime");
		return context.getService(reference).getRuntimeDTO();
	}

	private FailedClientDTO failed(String name) {
		return Stream.of(state().failedClientDTOs).filter(c -> c.name.equals(name)).findFirst().orElse(null);
	}

	private boolean listed(String name) {
		return Stream.of(state().clientDTOs).anyMatch(c -> c.name.equals(name));
	}

	/** Unlike await, this leaves the message to the test. */
	private static boolean reached(BooleanSupplier condition) {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (!condition.getAsBoolean()) {
			if (System.nanoTime() > end) {
				return false;
			}
			try {
				Thread.sleep(10);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError(e);
			}
		}
		return true;
	}

	private static Feature broken() {
		return features -> {
			throw new IllegalStateException("on purpose");
		};
	}

	/** Registers another feature which cannot be set up. */
	private static Feature nesting() {
		return features -> {
			features.register(broken());
			return true;
		};
	}

	/** The setup works: a feature service which fails itself is reported, the client exists without it. */
	@Test
	void brokenFeatureOfAllClientsIsReported() throws Exception {
		whiteboard.register(Feature.class, broken(), Map.of(CLIENT_SELECT, "(" + CLIENT_NAME + "=*)"));
		await(() -> state().failedExtensionDTOs.length == 1);
		configure("x");
		assertTrue(reached(() -> exists("x") && listed("x")), "the client is neither registered nor listed");
		assertTrue(state().failedExtensionDTOs[0].message.contains("on purpose"), state().failedExtensionDTOs[0].message);
	}

	@Test
	void featureWhichRegistersABrokenFeatureDoesNotStopTheClientWhiteboard() throws Exception {
		whiteboard.register(Feature.class, nesting(), Map.of(CLIENT_SELECT, "(" + CLIENT_NAME + "=*)"));
		configure("x");
		assertTrue(reached(() -> exists("x") || failed("x") != null), "the client x is neither registered nor reported as failed");
		assertTrue(reached(() -> listed("x") || failed("x") != null), "the JakartarsClientRuntime does not know the client x");
		assertTrue(reached(() -> state().failedExtensionDTOs.length == 1), "the feature is not reported");
	}

	@Test
	void featureWhichRegistersABrokenFeatureOnlyAffectsItsClient() throws Exception {
		configure("victim");
		await(() -> exists("victim") && listed("victim"));
		whiteboard.register(Feature.class, nesting(), Map.of(CLIENT_SELECT, "(" + CLIENT_NAME + "=victim)"));
		Thread.sleep(500);
		for (String name : new String[] { "a", "b", "c", "d" }) {
			configure(name);
		}
		assertTrue(reached(() -> Stream.of("a", "b", "c", "d").allMatch(this::listed)),
				() -> "the JakartarsClientRuntime does not list the new clients, but " + Stream.of(state().clientDTOs).map(c -> c.name).toList());
		assertTrue(Stream.of("a", "b", "c", "d").allMatch(this::exists), "not all clients are registered");
	}

	private void assertInvalidSettingOnlyFailsItsClient(String setting, Object value) throws Exception {
		configure("bad", setting, value);
		configure("good");
		assertTrue(reached(() -> exists("good")), "the client good is not registered");
		assertTrue(reached(() -> listed("good")), "the JakartarsClientRuntime does not list the client good");
		assertTrue(reached(() -> failed("bad") != null), "the client bad is not reported as failed");
		assertTrue(failed("bad").message.contains(setting.substring("sjrws.client.".length())), failed("bad").message);
		assertTrue(exists(".default"), "the default client is gone");
		assertNull(failed("good"));
	}

	/** The setup works: a setting which is checked early only fails its client. */
	@Test
	void invalidReadTimeoutOnlyFailsItsClient() throws Exception {
		assertInvalidSettingOnlyFailsItsClient("sjrws.client.read.timeout", "abc");
	}

	@Test
	void invalidMaxEntitySizeOnlyFailsItsClient() throws Exception {
		assertInvalidSettingOnlyFailsItsClient("sjrws.client.max.entity.size", "abc");
	}

	@Test
	void negativeMaxEntitySizeOnlyFailsItsClient() throws Exception {
		assertInvalidSettingOnlyFailsItsClient("sjrws.client.max.entity.size", -1);
	}

	@Test
	void invalidTotalTimeoutOnlyFailsItsClient() throws Exception {
		assertInvalidSettingOnlyFailsItsClient("sjrws.client.total.timeout", "abc");
	}

	@Test
	void invalidMinDataRateOnlyFailsItsClient() throws Exception {
		assertInvalidSettingOnlyFailsItsClient("sjrws.client.min.data.rate", "abc");
	}

	/** The setup works: several filters select the application. */
	@Test
	void resourceWithSeveralApplicationFiltersIsServed() {
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.application.select",
				new String[] { "(osgi.jakartars.name=.default)", "(osgi.jakartars.name=none)" }));
		assertEquals(200, whiteboard.status("hello"));
	}

	@Test
	void nullInApplicationSelectDoesNotStopTheWhiteboard() {
		long before = whiteboard.changeCount();
		whiteboard.register(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.application.select",
				new String[] { "(osgi.jakartars.name=.default)", null }));
		assertTrue(reached(() -> whiteboard.changeCount() > before), "the whiteboard did not process the service");
		whiteboard.register(Other.class, new Other(), RESOURCE);
		assertTrue(reached(() -> whiteboard.status("other") == 200), "a resource which was registered later is not served");
	}

	@Test
	void nullInExtensionSelectDoesNotStopTheWhiteboard() {
		whiteboard.register(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.extension.select",
				new String[] { "(osgi.jakartars.name=.default)", null }));
		whiteboard.register(Other.class, new Other(), RESOURCE);
		assertTrue(reached(() -> whiteboard.status("other") == 200), "a resource which was registered later is not served");
	}

	@Test
	void nullInClientSelectDoesNotStopTheClientWhiteboard() throws Exception {
		ClientRequestFilter filter = request -> request.abortWith(Response.ok("filtered").build());
		whiteboard.register(ClientRequestFilter.class, filter,
				Map.of(CLIENT_SELECT, new String[] { "(" + CLIENT_NAME + "=x)", null }));
		configure("x");
		assertTrue(reached(() -> exists("x") || failed("x") != null), "the client x is neither registered nor reported as failed");
		assertTrue(reached(() -> listed("x") || failed("x") != null), "the JakartarsClientRuntime does not know the client x");
	}

	/** Whatever the base path is, other applications are served. */
	@Test
	void strangeBasePathDoesNotStopTheWhiteboard() {
		for (String base : new String[] { "/../x", "/%zz", "/%ff", "/%2f", "/%00", "/\ud800", "/a b", "/{x}", "http://x", "/a\nb" }) {
			whiteboard.register(Application.class, new EmptyApplication(), with(Map.of(), "osgi.jakartars.application.base", base));
		}
		whiteboard.register(Other.class, new Other(), RESOURCE);
		assertTrue(reached(() -> whiteboard.status("other") == 200), "a resource which was registered later is not served");
		assertTrue(reached(() -> Stream.of(whiteboard.runtime().getRuntimeDTO().failedApplicationDTOs)
				.anyMatch(a -> a.failureReason == DTOConstants.FAILURE_REASON_VALIDATION_FAILED)), "the wrong path is not reported");
	}
}
