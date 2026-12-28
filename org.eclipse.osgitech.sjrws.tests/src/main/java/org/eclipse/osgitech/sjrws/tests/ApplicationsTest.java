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

import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.EXTENSION;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.RESOURCE;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.await;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.tests.Resources.Hello;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.test.common.annotation.InjectBundleContext;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.Application;

/**
 * Applications which are replaced while the whiteboard runs, as far as the TCK of chapter 151 does
 * not cover it: there every test starts with an empty whiteboard.
 */
@Timeout(30)
class ApplicationsTest {

	/** An application with a resource of its own. */
	public static class Greeting extends Application {

		private final String text;

		Greeting(String text) {
			this.text = text;
		}

		@Override
		public Set<Object> getSingletons() {
			return Set.of(new Hello(text));
		}
	}

	/** Shows that the extension was applied. */
	public static class Tenant implements ContainerResponseFilter {

		@Override
		public void filter(ContainerRequestContext request, ContainerResponseContext response) {
			response.getHeaders().putSingle("X-Tenant", "blue");
		}
	}

	@InjectBundleContext
	BundleContext context;

	private WhiteboardFixture whiteboard;
	private long count;

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
		count = whiteboard.changeCount();
	}

	@AfterEach
	void close() {
		whiteboard.close();
	}

	private static Map<String, Object> application(String name, String base, Object... more) {
		return with(with(Map.of(), "osgi.jakartars.name", name, "osgi.jakartars.application.base", base), more);
	}

	/** Every change is told to those who watch the runtime service, and the address stays the one which answers. */
	private void assertChanged(String step) {
		await(() -> whiteboard.changeCount() > count);
		count = whiteboard.changeCount();
		String[] endpoints = (String[]) whiteboard.reference().getProperty("osgi.jakartars.endpoint");
		assertTrue(endpoints.length > 0 && Stream.of(endpoints).allMatch(e -> e.matches("https?://[^/]+(/.*)?/")), step);
		RuntimeDTO runtime = whiteboard.runtime().getRuntimeDTO();
		assertEquals(whiteboard.reference().getProperty("service.id"), runtime.serviceDTO.id, step);
	}

	private String tenant(String path) {
		return whiteboard.get(path).headers().firstValue("X-Tenant").orElse(null);
	}

	@Test
	void defaultApplicationIsReplacedAndComesBack() {
		whiteboard.add(Hello.class, new Hello("whiteboard"), RESOURCE);
		assertChanged("resource");
		assertEquals("whiteboard", whiteboard.get("hello").body());

		ServiceRegistration<Application> own = whiteboard.register(Application.class, new Application(), application(".default", "/own"));
		assertChanged("own default application");
		assertEquals("whiteboard", whiteboard.get("own/hello").body());
		assertEquals(404, whiteboard.status("hello"));
		RuntimeDTO runtime = whiteboard.runtime().getRuntimeDTO();
		assertEquals("/own", runtime.defaultApplication.base);
		assertEquals(own.getReference().getProperty("service.id"), runtime.defaultApplication.serviceId);

		// replaced by one with a higher ranking, which is then the only one
		ServiceRegistration<Application> better = whiteboard.register(Application.class, new Greeting("better"),
				application(".default", "/better", "service.ranking", 10));
		assertChanged("better default application");
		assertEquals("better", whiteboard.get("better/hello").body());
		assertEquals(404, whiteboard.status("own/hello"));
		runtime = whiteboard.runtime().getRuntimeDTO();
		assertEquals(1, runtime.failedApplicationDTOs.length);
		assertEquals(DTOConstants.FAILURE_REASON_DUPLICATE_NAME, runtime.failedApplicationDTOs[0].failureReason);
		assertEquals(own.getReference().getProperty("service.id"), runtime.failedApplicationDTOs[0].serviceId);

		better.unregister();
		assertChanged("back to the own one");
		assertEquals("whiteboard", whiteboard.get("own/hello").body());
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedApplicationDTOs.length);

		own.unregister();
		assertChanged("back to the implicit one");
		assertEquals("whiteboard", whiteboard.get("hello").body());
		assertEquals("/", whiteboard.runtime().getRuntimeDTO().defaultApplication.base);
	}

	/** Extensions find their applications by any property of the application service, also when it changes later. */
	/** A resource whose requests take as long as the test wants. */
	@Path("wait")
	public static class Waiting {

		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);

		@GET
		public String get() throws InterruptedException {
			entered.countDown();
			release.await(20, TimeUnit.SECONDS);
			return "waited";
		}
	}

	/** An application with slow requests must not take the places of the server from the others. */
	@Test
	void applicationWithALimitOfItsOwn() throws Exception {
		Waiting waiting = new Waiting();
		whiteboard.register(Application.class, new Application() {

			@Override
			public Set<Object> getSingletons() {
				return Set.of(waiting, new Hello("slow"));
			}
		}, application(".default", "/slow", "sjrws.application.max.requests", 1));
		// the default application of the whiteboard has no properties, so an own one is the way to limit it
		assertChanged("default application with a limit");
		whiteboard.register(Application.class, new Greeting("fast"), application("fast", "/fast"));
		assertChanged("application without a limit");

		CompletableFuture<String> held = CompletableFuture.supplyAsync(() -> whiteboard.get("slow/wait").body());
		try {
			assertTrue(waiting.entered.await(10, TimeUnit.SECONDS), "not processed");
			assertEquals(503, whiteboard.status("slow/hello"));
			assertEquals("fast", whiteboard.get("fast/hello").body());
		} finally {
			waiting.release.countDown();
		}
		assertEquals("waited", held.get(10, TimeUnit.SECONDS));

		// a typing error must not remove the limit without anybody noticing
		whiteboard.register(Application.class, new Greeting("wrong"),
				application("wrong", "/wrong", "sjrws.application.max.requests", "many"));
		assertChanged("application with an invalid limit");
		assertEquals(404, whiteboard.status("wrong/hello"));
		RuntimeDTO runtime = whiteboard.runtime().getRuntimeDTO();
		assertEquals(List.of("wrong"), Stream.of(runtime.failedApplicationDTOs).map(a -> a.name).toList());
		assertTrue(String.valueOf(runtime.failedApplicationDTOs[0].getClass().getField("message").get(runtime.failedApplicationDTOs[0]))
				.contains("sjrws.application.max.requests"), "the failure has to name the property");
	}

	@Test
	void extensionsFollowThePropertiesOfTheApplications() {
		ServiceRegistration<Application> blue = whiteboard.register(Application.class, new Greeting("one"),
				application("one", "/one", "tenant", "blue"));
		assertChanged("first application");
		whiteboard.register(Application.class, new Greeting("two"), application("two", "/two", "tenant", "red"));
		assertChanged("second application");
		whiteboard.register(ContainerResponseFilter.class, new Tenant(),
				with(EXTENSION, "osgi.jakartars.application.select", "(tenant=blue)", "osgi.jakartars.name", "tenant"));
		assertChanged("extension");
		assertEquals("blue", tenant("one/hello"));
		assertEquals(null, tenant("two/hello"));
		assertEquals(List.of("one"), applicationsWithExtensions());

		blue.setProperties(new Hashtable<>(application("one", "/one", "tenant", "green")));
		assertChanged("changed property");
		assertEquals(null, tenant("one/hello"));
		assertEquals(List.of(), applicationsWithExtensions());
		RuntimeDTO runtime = whiteboard.runtime().getRuntimeDTO();
		assertEquals(1, runtime.failedExtensionDTOs.length, "an extension without an application is reported");
		assertEquals(DTOConstants.FAILURE_REASON_REQUIRED_APPLICATION_UNAVAILABLE, runtime.failedExtensionDTOs[0].failureReason);

		// replaced by another service with the same name and path
		blue.unregister();
		assertChanged("removed");
		assertEquals(404, whiteboard.status("one/hello"));
		whiteboard.register(Application.class, new Greeting("new"), application("one", "/one", "tenant", "blue"));
		assertChanged("replaced");
		assertEquals("new", whiteboard.get("one/hello").body());
		assertEquals("blue", tenant("one/hello"));
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedExtensionDTOs.length);
	}

	private List<String> applicationsWithExtensions() {
		return Stream.of(whiteboard.runtime().getRuntimeDTO().applicationDTOs)
				.filter(a -> Stream.of(a.extensionDTOs).anyMatch(e -> "tenant".equals(e.name))).map(a -> a.name).toList();
	}
}
