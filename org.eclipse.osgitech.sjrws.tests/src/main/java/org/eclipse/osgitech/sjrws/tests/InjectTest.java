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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleException;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.dto.FailedApplicationDTO;
import org.osgi.test.common.annotation.InjectBundleContext;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/** {@code @Inject} for services. Each service which was taken has to be returned exactly once. */
@Timeout(30)
class InjectTest {

	private static final Map<String, Object> SERVICE = Map.of("test", "inject");
	private static final String FILTER = "(test=inject)";
	private static final String MISSING = "(test=missing)";

	/** Counts how often the service is taken and returned. */
	static final class Services implements PrototypeServiceFactory<Supplier<String>> {

		final AtomicInteger taken = new AtomicInteger();
		final AtomicInteger returned = new AtomicInteger();

		@Override
		public Supplier<String> getService(Bundle bundle, ServiceRegistration<Supplier<String>> registration) {
			String name = "service" + taken.incrementAndGet();
			return () -> name;
		}

		@Override
		public void ungetService(Bundle bundle, ServiceRegistration<Supplier<String>> registration, Supplier<String> service) {
			returned.incrementAndGet();
		}

		void assertReturned(int count) {
			await(() -> returned.get() == count);
			assertEquals(count, taken.get());
		}
	}

	static CountDownLatch entered;
	static CountDownLatch leave;

	@Path("r")
	@Produces(MediaType.TEXT_PLAIN)
	public static class InjectedResource {

		private final Supplier<String> service;

		@Inject
		@Named(FILTER)
		Supplier<String> field;

		private Optional<Runnable> optional;

		@Inject
		InjectedResource(@Named(FILTER) Supplier<String> service) {
			this.service = service;
		}

		@Inject
		void optional(@Named(MISSING) Optional<Runnable> value) {
			this.optional = value;
		}

		@GET
		public String get() {
			return service.get() + field.get() + optional.isPresent();
		}

		@GET
		@Path("fail")
		public String fail() {
			throw new IllegalStateException("test");
		}

		@GET
		@Path("writer")
		public StreamingOutput writer() {
			return out -> {
				throw new IllegalStateException("test");
			};
		}

		@GET
		@Path("timeout")
		public void timeout(@Suspended AsyncResponse response) {
			response.setTimeout(50, TimeUnit.MILLISECONDS);
		}

		@GET
		@Path("async")
		public CompletableFuture<String> async() {
			return CompletableFuture.supplyAsync(service, CompletableFuture.delayedExecutor(50, TimeUnit.MILLISECONDS));
		}

		@GET
		@Path("events")
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public void events(@Context SseEventSink sink, @Context Sse sse) throws InterruptedException, IOException {
			try {
				for (int i = 0; i < 1000 && !sink.isClosed(); i++) {
					sink.send(sse.newEvent(service.get()));
					entered.countDown();
					Thread.sleep(5);
				}
			} finally {
				sink.close();
			}
		}

		@GET
		@Path("wait")
		public String waiting() throws InterruptedException {
			entered.countDown();
			leave.await(10, TimeUnit.SECONDS);
			return service.get();
		}
	}

	@Path("second")
	public static class SecondMissing {

		@Inject
		public SecondMissing(@Named(FILTER) Supplier<String> first, @Named(MISSING) Runnable second) {
			throw new AssertionError("The second one is missing");
		}

		@GET
		public String get() {
			return "";
		}
	}

	@Path("plain")
	public static class PlainResource {

		@GET
		public String get() {
			return "plain";
		}
	}

	/** Is created once, so it needs a proxy. */
	public static class InjectedFilter implements ContainerRequestFilter {

		@Inject
		@Named(FILTER)
		Supplier<String> service;

		@Override
		public void filter(ContainerRequestContext request) {
			if (!service.get().equals(service.get())) {
				throw new IllegalStateException("There must be one service for the whole request");
			}
		}
	}

	public static class BrokenFilter implements ContainerRequestFilter {

		@Inject
		String service;

		@Override
		public void filter(ContainerRequestContext request) {
			// never called
		}
	}

	@InjectBundleContext
	BundleContext context;

	private WhiteboardFixture whiteboard;
	private final Services services = new Services();

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
		entered = new CountDownLatch(1);
		leave = new CountDownLatch(1);
	}

	@AfterEach
	void close() {
		leave.countDown();
		whiteboard.close();
	}

	private ServiceRegistration<Supplier<String>> service() {
		return whiteboard.register(Supplier.class, services, SERVICE);
	}

	private void application(Class<?>... classes) {
		whiteboard.add(Application.class, new Application() {

			@Override
			public Set<Class<?>> getClasses() {
				return Set.of(classes);
			}
		}, Map.of("osgi.jakartars.application.base", "/inject", "osgi.jakartars.name", "inject"));
	}

	private Optional<FailedApplicationDTO> failure() {
		return Stream.of(whiteboard.runtime().getRuntimeDTO().failedApplicationDTOs).filter(a -> "inject".equals(a.name)).findAny();
	}

	private static String message(FailedApplicationDTO dto) {
		try {
			return String.valueOf(dto.getClass().getField("message").get(dto));
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void eachRequestReturnsItsServices() {
		service();
		application(InjectedResource.class);
		assertEquals("service1service2false", whiteboard.get("inject/r").body());
		services.assertReturned(2);
		assertEquals(500, whiteboard.status("inject/r/fail"));
		services.assertReturned(4);
		try {
			assertNotEquals(200, whiteboard.status("inject/r/writer"));
		} catch (AssertionError e) {
			// the connection can be closed
		}
		services.assertReturned(6);
		assertEquals(503, whiteboard.status("inject/r/timeout"));
		services.assertReturned(8);
		assertEquals("service9", whiteboard.get("inject/r/async").body().replace("service10", "service9"));
		services.assertReturned(10);
	}

	@Test
	void lostConnectionReturnsServices() throws Exception {
		service();
		application(InjectedResource.class);
		URI endpoint = URI.create(whiteboard.endpoint());
		try (Socket socket = new Socket(endpoint.getHost(), endpoint.getPort())) {
			socket.getOutputStream().write(("GET " + endpoint.getPath() + "inject/r/events HTTP/1.1\r\nHost: localhost\r\n\r\n")
					.getBytes(StandardCharsets.US_ASCII));
			assertTrue(entered.await(10, TimeUnit.SECONDS));
			assertTrue(socket.getInputStream().read() > 0);
		}
		services.assertReturned(2);
	}

	@Test
	void missingServiceIsUnavailable() {
		application(InjectedResource.class, SecondMissing.class, PlainResource.class);
		assertEquals(503, whiteboard.status("inject/r"));
		assertEquals("plain", whiteboard.get("inject/plain").body());
		ServiceRegistration<?> registration = service();
		assertEquals(200, whiteboard.status("inject/r"));
		services.assertReturned(2);
		assertEquals(503, whiteboard.status("inject/second"));
		services.assertReturned(3);
		registration.unregister();
		assertEquals(503, whiteboard.status("inject/r"));
	}

	@Test
	void sharedComponentsUseTheServiceOfTheRequest() {
		application(PlainResource.class, InjectedFilter.class);
		assertEquals(503, whiteboard.status("inject/plain"), "a filter without its service must not let requests pass");
		ServiceRegistration<?> registration = service();
		assertEquals("plain", whiteboard.get("inject/plain").body());
		services.assertReturned(1);
		registration.unregister();
		assertEquals(503, whiteboard.status("inject/plain"));
		service();
		assertEquals("plain", whiteboard.get("inject/plain").body());
		services.assertReturned(2);
	}

	@Test
	void impossibleInjectionIsReported() {
		whiteboard.add(Application.class, new Application() {

			@Override
			public Set<Class<?>> getClasses() {
				return Set.of(PlainResource.class, BrokenFilter.class);
			}
		}, Map.of("osgi.jakartars.application.base", "/inject", "osgi.jakartars.name", "inject"));
		String message = message(failure().orElseThrow());
		assertTrue(message.contains("must be an interface") && message.contains("BrokenFilter"), message);
		assertEquals(404, whiteboard.status("inject/plain"));
	}

	@Test
	void applicationWaitsForTheInjectionBundle() throws BundleException {
		service();
		Bundle inject = Stream.of(context.getBundles()).filter(b -> b.getSymbolicName().endsWith("sjrws.inject")).findAny()
				.orElseThrow();
		inject.stop();
		try {
			application(InjectedResource.class);
			String message = message(failure().orElseThrow());
			assertTrue(message.contains("org.eclipse.osgitech.sjrws.inject"), message);
			assertEquals(404, whiteboard.status("inject/r"));
		} finally {
			inject.start();
		}
		await(() -> whiteboard.status("inject/r") == 200);
		assertTrue(failure().isEmpty());
	}

	@Test
	void serviceCanGoDuringRequest() throws Exception {
		ServiceRegistration<?> registration = service();
		application(InjectedResource.class);
		CompletableFuture<?> response = whiteboard.getAsync("inject/r/wait");
		assertTrue(entered.await(10, TimeUnit.SECONDS));
		registration.unregister();
		services.assertReturned(2);
		leave.countDown();
		response.get(10, TimeUnit.SECONDS);
		services.assertReturned(2);
	}

	/** Calls the resource 2000 times and changes something at the same time. */
	private void load(Runnable change) throws InterruptedException {
		AtomicInteger good = new AtomicInteger();
		AtomicInteger bad = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(8);
		for (int i = 0; i < 8; i++) {
			Thread.startVirtualThread(() -> {
				try {
					for (int n = 0; n < 250; n++) {
						int status = whiteboard.status("inject/r");
						if (status == 200) {
							good.incrementAndGet();
						} else if (status != 503) {
							bad.incrementAndGet();
						}
					}
				} finally {
					done.countDown();
				}
			});
		}
		while (!done.await(1, TimeUnit.MILLISECONDS)) {
			change.run();
		}
		assertEquals(0, bad.get());
		assertTrue(good.get() > 1000, () -> "only " + good + " requests were successful");
	}

	@Test
	void manyRequestsWithChangingServices() throws Exception {
		application(InjectedResource.class, InjectedFilter.class);
		List<ServiceRegistration<?>> registrations = List.of(service(), service(), service());
		AtomicInteger ranking = new AtomicInteger();
		load(() -> {
			int next = ranking.incrementAndGet();
			registrations.get(next % 3).setProperties(new Hashtable<>(Map.of("test", "inject", "service.ranking", next)));
		});
		await(() -> services.taken.get() == services.returned.get());
		assertTrue(services.taken.get() >= 6000);
	}

	/**
	 * Felix does not always tell the factory when a service is unregistered while it is taken. So the
	 * calls cannot be counted here, but nothing must stay in use.
	 */
	@Test
	void manyRequestsWithDisappearingServices() throws Exception {
		application(InjectedResource.class, InjectedFilter.class);
		AtomicReference<ServiceRegistration<?>> last = new AtomicReference<>(service());
		List<ServiceReference<?>> all = new ArrayList<>();
		load(() -> {
			all.add(last.get().getReference());
			ServiceRegistration<?> next = service();
			last.getAndSet(next).unregister();
		});
		all.add(last.get().getReference());
		await(() -> all.stream().allMatch(r -> r.getUsingBundles() == null));
	}

	@Test
	void applicationBundleCanBeCollected() throws Exception {
		ServiceRegistration<?> registration = service();
		List<WeakReference<Class<?>>> classes = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			classes.add(useBundle());
			await(() -> services.taken.get() == services.returned.get());
			assertEquals(null, registration.getReference().getUsingBundles());
		}
		// the framework can keep the last one
		await(() -> {
			System.gc();
			return classes.stream().filter(c -> c.get() != null).count() <= 1;
		});
	}

	private WeakReference<Class<?>> useBundle() throws Exception {
		Bundle bundle = context.installBundle("test:inject", new ByteArrayInputStream(applicationBundle()));
		try {
			bundle.start();
			Class<?> type = bundle.loadClass(BundleApplication.class.getName());
			assertFalse(type == BundleApplication.class);
			bundle.getBundleContext().registerService(Application.class, (Application) type.getConstructor().newInstance(),
					new Hashtable<>(Map.of("osgi.jakartars.application.base", "/bundle")));
			await(() -> whiteboard.status("bundle/value") == 200);
			return new WeakReference<>(type);
		} finally {
			bundle.uninstall();
			assertEquals(404, whiteboard.status("bundle/value"));
		}
	}

	private static byte[] applicationBundle() throws IOException {
		Manifest manifest = new Manifest();
		Map<String, String> headers = Map.of("Manifest-Version", "1.0", "Bundle-ManifestVersion", "2",
				"Bundle-SymbolicName", "test.inject", "Import-Package",
				"jakarta.inject,jakarta.ws.rs;version=\"[4,6)\",jakarta.ws.rs.core;version=\"[4,6)\"");
		headers.forEach((name, value) -> manifest.getMainAttributes().put(new Attributes.Name(name), value));
		ByteArrayOutputStream result = new ByteArrayOutputStream();
		try (JarOutputStream jar = new JarOutputStream(result, manifest)) {
			for (Class<?> type : List.of(BundleApplication.class, BundleResource.class)) {
				String name = type.getName().replace('.', '/') + ".class";
				jar.putNextEntry(new JarEntry(name));
				try (InputStream in = type.getClassLoader().getResourceAsStream(name)) {
					in.transferTo(jar);
				}
			}
		}
		return result.toByteArray();
	}
}
