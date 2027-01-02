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

import static org.gecko.sjrws.tests.WhiteboardFixture.EXTENSION;
import static org.gecko.sjrws.tests.WhiteboardFixture.RESOURCE;
import static org.gecko.sjrws.tests.WhiteboardFixture.await;
import static org.gecko.sjrws.tests.WhiteboardFixture.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.gecko.sjrws.runtime.dto.FailedApplicationMessageDTO;
import org.gecko.sjrws.runtime.dto.FailedExtensionMessageDTO;
import org.gecko.sjrws.tests.Resources.EmptyApplication;
import org.gecko.sjrws.tests.Resources.Hello;
import org.gecko.sjrws.tests.Resources.Prefix;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.runtime.dto.FailedExtensionDTO;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.test.common.annotation.InjectBundleContext;

import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.DynamicFeature;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.WriterInterceptor;

/**
 * An application must never be reachable without a filter which is registered for it. A filter whose own
 * {@code osgi.jakartars.extension.select} is not satisfied must not be used, so its application is locked.
 */
@Timeout(20)
class LockedApplicationTest {

	private static final String EXTENSION_SELECT = "osgi.jakartars.extension.select";
	private static final String REQUIRED = "(osgi.jakartars.name=required)";

	@InjectBundleContext
	BundleContext context;

	private WhiteboardFixture whiteboard;

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
	}

	@AfterEach
	void close() {
		whiteboard.close();
	}

	private static ContainerRequestFilter login() {
		return request -> request.abortWith(Response.status(401).build());
	}

	private RuntimeDTO state() {
		return whiteboard.runtime().getRuntimeDTO();
	}

	private void assertLocked(String path) {
		RuntimeDTO state = state();
		int filters = 0;
		for (FailedExtensionDTO failed : state.failedExtensionDTOs) {
			String reason = ((FailedExtensionMessageDTO) failed).message;
			if (reason.contains("has no extension for " + REQUIRED)) {
				filters++;
				assertEquals(DTOConstants.FAILURE_REASON_REQUIRED_EXTENSIONS_UNAVAILABLE, failed.failureReason);
			} else {
				// the extensions of other bundles in this framework, which lose their application
				assertTrue(reason.endsWith("is not available itself"), failed.name + ": " + reason);
			}
		}
		assertEquals(1, filters, "the filter is reported");
		assertEquals(404, whiteboard.status(path), "the application must not be reachable without its filter");
		state = state();
		assertEquals(1, state.failedApplicationDTOs.length, "the locked application is reported");
		assertEquals(DTOConstants.FAILURE_REASON_REQUIRED_EXTENSIONS_UNAVAILABLE, state.failedApplicationDTOs[0].failureReason);
		String message = ((FailedApplicationMessageDTO) state.failedApplicationDTOs[0]).message;
		assertTrue(message.contains("locked"), message);
	}

	/** The setup works: with its requirement, the filter protects the application. */
	@Test
	void filterWithSatisfiedRequirementIsUsed() {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		whiteboard.add(WriterInterceptor.class, new Prefix("x"), with(EXTENSION, "osgi.jakartars.name", "required"));
		whiteboard.add(ContainerRequestFilter.class, login(), with(EXTENSION, EXTENSION_SELECT, REQUIRED));
		assertEquals(401, whiteboard.status("hello"));
		assertEquals(0, state().failedExtensionDTOs.length);
		assertEquals(0, state().failedApplicationDTOs.length);
	}

	/** The setup works: a filter which fails for another reason locks the application. */
	@Test
	void filterWhoseServiceCannotBeObtainedLocksTheApplication() {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		ServiceRegistration<ContainerRequestFilter> filter = whiteboard.register(ContainerRequestFilter.class,
				new PrototypeServiceFactory<ContainerRequestFilter>() {

					@Override
					public ContainerRequestFilter getService(Bundle bundle, ServiceRegistration<ContainerRequestFilter> registration) {
						return null;
					}

					@Override
					public void ungetService(Bundle bundle, ServiceRegistration<ContainerRequestFilter> registration,
							ContainerRequestFilter service) {
						// nothing to do
					}
				}, EXTENSION);
		await(() -> state().failedApplicationDTOs.length == 1);
		assertEquals(404, whiteboard.status("hello"));
		assertEquals(1, state().failedApplicationDTOs.length);
		filter.unregister();
		assertEquals(200, whiteboard.status("hello"));
	}

	@Test
	void filterWithUnsatisfiedRequirementLocksTheDefaultApplication() {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		assertEquals(200, whiteboard.status("hello"));
		ServiceRegistration<ContainerRequestFilter> filter = whiteboard.add(ContainerRequestFilter.class, login(),
				with(EXTENSION, EXTENSION_SELECT, REQUIRED));
		assertLocked("hello");
		filter.unregister();
		assertEquals(200, whiteboard.status("hello"));
		assertEquals(0, state().failedApplicationDTOs.length);
	}

	/** For example the bundle of the required extension is stopped. */
	@Test
	void applicationIsLockedWhenTheRequirementOfItsFilterGoes() {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		ServiceRegistration<Prefix> required = whiteboard.add(WriterInterceptor.class, new Prefix("x"),
				with(EXTENSION, "osgi.jakartars.name", "required"));
		whiteboard.add(ContainerRequestFilter.class, login(), with(EXTENSION, EXTENSION_SELECT, REQUIRED));
		assertEquals(401, whiteboard.status("hello"));
		required.unregister();
		assertLocked("hello");
		whiteboard.add(WriterInterceptor.class, new Prefix("x"), with(EXTENSION, "osgi.jakartars.name", "required"));
		assertEquals(401, whiteboard.status("hello"));
	}

	@Test
	void filterWithUnsatisfiedRequirementLocksOnlyItsApplication() {
		for (String name : new String[] { "one", "two" }) {
			whiteboard.add(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/" + name, "osgi.jakartars.name", name));
		}
		whiteboard.add(Hello.class, new Hello("secret"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=*)"));
		assertEquals(200, whiteboard.status("one/hello"));
		whiteboard.add(ContainerRequestFilter.class, login(),
				with(EXTENSION, EXTENSION_SELECT, REQUIRED, "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		assertEquals(200, whiteboard.status("two/hello"));
		assertLocked("one/hello");
		assertEquals("one", state().failedApplicationDTOs[0].name);
	}

	/** A feature can register filters. */
	@Test
	void featureWithUnsatisfiedRequirementLocksTheDefaultApplication() {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		Feature feature = features -> {
			features.register(login());
			return true;
		};
		whiteboard.add(Feature.class, feature, with(EXTENSION, EXTENSION_SELECT, REQUIRED));
		assertLocked("hello");
	}

	@Test
	void dynamicFeatureWithUnsatisfiedRequirementLocksTheDefaultApplication() {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		DynamicFeature feature = (resource, features) -> features.register(login());
		whiteboard.add(DynamicFeature.class, feature, with(EXTENSION, EXTENSION_SELECT, REQUIRED));
		assertLocked("hello");
	}

	/** Other extensions fail on their own, as before. */
	@Test
	void otherExtensionWithUnsatisfiedRequirementDoesNotLock() {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		whiteboard.add(WriterInterceptor.class, new Prefix("x"), with(EXTENSION, EXTENSION_SELECT, REQUIRED));
		await(() -> state().failedExtensionDTOs.length == 1);
		assertEquals("a", whiteboard.get("hello").body());
		assertEquals(0, state().failedApplicationDTOs.length);
	}
}
