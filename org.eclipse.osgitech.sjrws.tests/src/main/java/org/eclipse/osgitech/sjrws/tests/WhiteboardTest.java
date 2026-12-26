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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.osgitech.sjrws.runtime.dto.FailedApplicationMessageDTO;
import org.eclipse.osgitech.sjrws.runtime.dto.FailedExtensionMessageDTO;
import org.eclipse.osgitech.sjrws.runtime.dto.FailedResourceMessageDTO;
import org.eclipse.osgitech.sjrws.tests.Resources.EmptyApplication;
import org.eclipse.osgitech.sjrws.tests.Resources.Events;
import org.eclipse.osgitech.sjrws.tests.Resources.Hello;
import org.eclipse.osgitech.sjrws.tests.Resources.Prefix;
import org.eclipse.osgitech.sjrws.tests.Resources.SelfRemoving;
import org.eclipse.osgitech.sjrws.tests.Resources.Slow;
import org.eclipse.osgitech.sjrws.tests.Resources.Suspending;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.test.common.annotation.InjectBundleContext;

import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.ext.WriterInterceptor;

import jakarta.ws.rs.core.Feature;

/** The dynamics of the whiteboard, requirements D-1 to D-9. */
@Timeout(20)
class WhiteboardTest {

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

	private static long secondsFor(Runnable action) {
		long start = System.nanoTime();
		action.run();
		return TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
	}

	@Test
	void nothingIsServedAfterUnregister() {
		for (int i = 0; i < 50; i++) {
			ServiceRegistration<Hello> registration = whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
			assertEquals("a", whiteboard.get("hello").body());
			registration.unregister();
			assertEquals(404, whiteboard.status("hello"));
		}
	}

	@Test
	void runningRequestsAreCompleted() throws Exception {
		Slow slow = new Slow();
		ServiceRegistration<Slow> registration = whiteboard.add(Slow.class, slow, RESOURCE);
		CompletableFuture<HttpResponse<String>> response = whiteboard.getAsync("slow");
		slow.entered.await();

		CompletableFuture<Void> unregister = CompletableFuture.runAsync(registration::unregister);
		await(() -> whiteboard.status("slow") == 404);
		assertFalse(unregister.isDone(), "must wait for the request");
		slow.release.countDown();

		assertEquals("done", response.get(5, TimeUnit.SECONDS).body());
		unregister.get(2, TimeUnit.SECONDS);
	}

	@Test
	void waitingIsLimited() throws Exception {
		Slow slow = new Slow();
		ServiceRegistration<Slow> registration = whiteboard.add(Slow.class, slow, RESOURCE);
		CompletableFuture<HttpResponse<String>> response = whiteboard.getAsync("slow");
		slow.entered.await();

		long seconds = secondsFor(registration::unregister);
		assertTrue(seconds >= 3 && seconds < 10, () -> "took " + seconds);
		slow.release.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS).body());
	}

	@Test
	void requestCanUnregisterItsOwnService() {
		SelfRemoving resource = new SelfRemoving();
		ServiceRegistration<SelfRemoving> registration = whiteboard.add(SelfRemoving.class, resource, RESOURCE);
		resource.unregister = registration::unregister;
		long seconds = secondsFor(() -> assertEquals("bye", whiteboard.get("suicide").body()));
		assertTrue(seconds < 2, () -> "took " + seconds);
		await(() -> whiteboard.status("suicide") == 404);
	}

	@Test
	void suspendedResponsesAreEnded() throws Exception {
		Suspending resource = new Suspending();
		ServiceRegistration<Suspending> registration = whiteboard.add(Suspending.class, resource, RESOURCE);
		CompletableFuture<HttpResponse<String>> response = whiteboard.getAsync("async");
		resource.entered.await();
		long seconds = secondsFor(registration::unregister);
		assertTrue(seconds < 2, () -> "took " + seconds);
		assertEquals(503, response.get(5, TimeUnit.SECONDS).statusCode());
	}

	@Test
	void eventStreamsAreEnded() throws Exception {
		Events events = new Events();
		ServiceRegistration<Events> registration = whiteboard.add(Events.class, events, RESOURCE);
		CompletableFuture<HttpResponse<String>> response = whiteboard.getAsync("events");
		events.entered.await();
		long seconds = secondsFor(registration::unregister);
		assertTrue(seconds < 2, () -> "took " + seconds);
		assertTrue(events.sink.isClosed());
		assertTrue(response.get(5, TimeUnit.SECONDS).body().contains("first"));
	}

	/** An endless response must neither delay a change nor a new request. */
	@Test
	void openStreamDoesNotBlockChanges() throws Exception {
		Events events = new Events();
		whiteboard.add(Events.class, events, RESOURCE);
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		whiteboard.getAsync("events");
		events.entered.await();
		for (int i = 0; i < 5; i++) {
			long seconds = secondsFor(() -> {
				ServiceRegistration<Prefix> extension = whiteboard.add(WriterInterceptor.class, new Prefix("x"), EXTENSION);
				assertEquals("xa", whiteboard.get("hello").body());
				extension.unregister();
				assertEquals("a", whiteboard.get("hello").body());
			});
			assertTrue(seconds < 2, () -> "took " + seconds);
		}
	}

	/** A change must not touch the requests of other applications. */
	@Test
	void openStreamSurvivesChangesOfOtherApplications() throws Exception {
		whiteboard.add(Application.class, new EmptyApplication(),
				with(Map.of(), "osgi.jakartars.application.base", "/other", "osgi.jakartars.name", "other"));
		Events events = new Events();
		whiteboard.add(Events.class, events, with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=other)"));
		whiteboard.getAsync("other/events");
		events.entered.await();
		for (int i = 0; i < 5; i++) {
			whiteboard.add(Hello.class, new Hello("a"), RESOURCE).unregister();
		}
		assertFalse(events.sink.isClosed());
	}

	@Test
	void prototypesLiveAsLongAsARequest() throws Exception {
		AtomicInteger created = new AtomicInteger();
		AtomicInteger open = new AtomicInteger();
		ServiceRegistration<Hello> registration = whiteboard.register(Hello.class, new PrototypeServiceFactory<Hello>() {

			@Override
			public Hello getService(Bundle bundle, ServiceRegistration<Hello> r) {
				open.incrementAndGet();
				return new Hello("n" + created.incrementAndGet());
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Hello> r, Hello service) {
				open.decrementAndGet();
			}
		}, RESOURCE);
		await(() -> whiteboard.status("hello") == 200);
		String first = whiteboard.get("hello").body();
		assertFalse(first.equals(whiteboard.get("hello").body()));
		await(() -> open.get() == 0);
		registration.unregister();
		assertEquals(0, open.get());
	}

	@Test
	void singletonsAreReleased() {
		ServiceRegistration<Hello> registration = whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		ServiceReference<Hello> reference = registration.getReference();
		assertEquals(200, whiteboard.status("hello"));
		assertEquals(1, reference.getUsingBundles().length);
		// is not selected any more, but still registered
		registration.setProperties(new Hashtable<>(with(RESOURCE, "osgi.jakartars.application.select", "(foo=bar)")));
		await(() -> reference.getUsingBundles() == null);
		assertEquals(404, whiteboard.status("hello"));
	}

	@Test
	void selectsApplicationsWithSeveralFilters() {
		for (String name : List.of("one", "two", "three")) {
			whiteboard.add(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/" + name, "osgi.jakartars.name", name));
		}
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.application.select",
				new String[] { "(osgi.jakartars.name=one)", "(osgi.jakartars.name=two)" }));
		assertEquals(200, whiteboard.status("one/hello"));
		assertEquals(200, whiteboard.status("two/hello"));
		assertEquals(404, whiteboard.status("three/hello"));
		assertEquals(404, whiteboard.status("hello"));
	}

	@Test
	void requiredExtensionComesAndGoes() {
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.extension.select", "(osgi.jakartars.name=x)"));
		assertEquals(404, whiteboard.status("hello"));
		for (int i = 0; i < 20; i++) {
			ServiceRegistration<Prefix> extension = whiteboard.add(WriterInterceptor.class, new Prefix("x"),
					with(EXTENSION, "osgi.jakartars.name", "x"));
			assertEquals("xa", whiteboard.get("hello").body());
			extension.unregister();
			assertEquals(404, whiteboard.status("hello"), "must never run without the extension");
		}
	}

	@Test
	void otherApplicationsAreNotAffected() throws Exception {
		whiteboard.add(Application.class, new EmptyApplication(), with(Map.of(), "osgi.jakartars.application.base", "/one",
				"osgi.jakartars.name", "one"));
		Slow slow = new Slow();
		whiteboard.add(Slow.class, slow, with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		CompletableFuture<HttpResponse<String>> response = whiteboard.getAsync("one/slow");
		slow.entered.await();
		ServiceRegistration<Hello> hello = whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		assertEquals("a", whiteboard.get("hello").body());
		assertTrue(secondsFor(hello::unregister) < 2);
		assertFalse(response.isDone());
		slow.release.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS).body());
	}

	/** While extensions change all the time, a request sees either all or nothing of a change. */
	@Test
	void changesAreAtomicUnderLoad() throws Exception {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		AtomicBoolean stop = new AtomicBoolean();
		AtomicInteger requests = new AtomicInteger();
		CompletableFuture<?>[] clients = new CompletableFuture<?>[4];
		for (int i = 0; i < clients.length; i++) {
			clients[i] = CompletableFuture.runAsync(() -> {
				while (!stop.get()) {
					HttpResponse<String> response = whiteboard.get("hello");
					requests.incrementAndGet();
					if (response.statusCode() != 200 || !response.body().matches("x?a")) {
						fail(response.statusCode() + " " + response.body());
					}
				}
			});
		}
		try {
			for (int i = 0; i < 100; i++) {
				ServiceRegistration<Prefix> extension = whiteboard.register(WriterInterceptor.class, new Prefix("x"), EXTENSION);
				Thread.sleep(3);
				extension.unregister();
			}
		} finally {
			stop.set(true);
		}
		CompletableFuture.allOf(clients).get(10, TimeUnit.SECONDS);
		assertTrue(requests.get() > 100, () -> requests + " requests");
	}

	@Test
	void unusableServiceIsReportedAndRecovers() {
		AtomicBoolean available = new AtomicBoolean();
		ServiceRegistration<Hello> registration = whiteboard.register(Hello.class, new PrototypeServiceFactory<Hello>() {

			@Override
			public Hello getService(Bundle bundle, ServiceRegistration<Hello> r) {
				return available.get() ? new Hello("a") : null;
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Hello> r, Hello service) {
				// nothing to do
			}
		}, RESOURCE);
		await(() -> whiteboard.runtime().getRuntimeDTO().failedResourceDTOs.length == 1);
		assertEquals(DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE,
				whiteboard.runtime().getRuntimeDTO().failedResourceDTOs[0].failureReason);
		available.set(true);
		registration.setProperties(new Hashtable<>(RESOURCE));
		await(() -> whiteboard.status("hello") == 200);
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedResourceDTOs.length);
	}

	/** A feature can register filters, so the application must not be reachable without it. */
	@Test
	void brokenFeatureLocksItsApplication() {
		for (String name : List.of("one", "two")) {
			whiteboard.add(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/" + name, "osgi.jakartars.name", name));
		}
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=*)"));
		assertEquals(200, whiteboard.status("one/hello"));
		// for example, because a bundle with optional imports is used without them
		ServiceRegistration<Feature> broken = whiteboard.add(Feature.class, features -> {
			throw new NoClassDefFoundError("com/example/Token");
		}, with(EXTENSION, "osgi.jakartars.name", "auth", "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		assertEquals(404, whiteboard.status("one/hello"));
		assertEquals(200, whiteboard.status("two/hello"));
		RuntimeDTO state = whiteboard.runtime().getRuntimeDTO();
		assertEquals(1, state.failedExtensionDTOs.length);
		assertEquals(1, state.failedApplicationDTOs.length);
		assertEquals("one", state.failedApplicationDTOs[0].name);
		String message = ((FailedApplicationMessageDTO) state.failedApplicationDTOs[0]).message;
		for (String part : List.of("locked", "\"auth\"", context.getBundle().getSymbolicName(), "NoClassDefFoundError: com/example/Token")) {
			assertTrue(message.contains(part), message);
		}
		broken.unregister();
		assertEquals(200, whiteboard.status("one/hello"));
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedApplicationDTOs.length);
	}

	@Test
	void brokenFilterLocksTheDefaultApplication() {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		ServiceRegistration<ContainerRequestFilter> filter = whiteboard.register(ContainerRequestFilter.class,
				new Unavailable<>(), EXTENSION);
		await(() -> whiteboard.runtime().getRuntimeDTO().failedApplicationDTOs.length == 1);
		assertEquals(404, whiteboard.status("hello"));
		filter.unregister();
		assertEquals(200, whiteboard.status("hello"));
	}

	@Test
	void otherBrokenExtensionsDoNotAffectTheApplication() {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		whiteboard.register(WriterInterceptor.class, new Unavailable<>(), EXTENSION);
		await(() -> whiteboard.runtime().getRuntimeDTO().failedExtensionDTOs.length == 1);
		assertEquals("a", whiteboard.get("hello").body());
	}

	@Test
	void failuresHaveMessages() {
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.name", "same"));
		assertFailure("already used by", with(RESOURCE, "osgi.jakartars.name", "same"));
		assertFailure("start with a dot", with(RESOURCE, "osgi.jakartars.name", ".x"));
		assertFailure("(foo", with(RESOURCE, "osgi.jakartars.application.select", "(foo"));
		assertFailure("(foo=bar)", with(RESOURCE, "osgi.jakartars.application.select", "(foo=bar)"));
		assertFailure("has no extension for (foo=bar)", with(RESOURCE, "osgi.jakartars.extension.select", "(foo=bar)"));
		whiteboard.add(String.class, "text", EXTENSION);
		String message = ((FailedExtensionMessageDTO) whiteboard.runtime().getRuntimeDTO().failedExtensionDTOs[0]).message;
		assertTrue(message.contains("not registered under a type of an extension"), message);
	}

	private void assertFailure(String expected, Map<String, Object> properties) {
		ServiceRegistration<Hello> registration = whiteboard.add(Hello.class, new Hello("b"), properties);
		String message = ((FailedResourceMessageDTO) whiteboard.runtime().getRuntimeDTO().failedResourceDTOs[0]).message;
		assertTrue(message.contains(expected), message);
		registration.unregister();
	}

	/** A service which cannot be obtained. */
	private static final class Unavailable<T> implements PrototypeServiceFactory<T> {

		@Override
		public T getService(Bundle bundle, ServiceRegistration<T> registration) {
			return null;
		}

		@Override
		public void ungetService(Bundle bundle, ServiceRegistration<T> registration, T service) {
			// nothing to do
		}
	}

	@Test
	void stoppingTheBundleLeavesNothingBehind() throws Exception {
		ServiceRegistration<Hello> registration = whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		Events events = new Events();
		whiteboard.add(Events.class, events, RESOURCE);
		CompletableFuture<HttpResponse<String>> stream = whiteboard.getAsync("events");
		events.entered.await();
		Bundle bundle = whiteboard.reference().getBundle();

		assertTrue(secondsFor(() -> stop(bundle)) < 3);
		stream.handle((r, e) -> null).get(5, TimeUnit.SECONDS);
		assertEquals(null, context.getServiceReference(JakartarsServiceRuntime.class));
		assertEquals(null, registration.getReference().getUsingBundles());
		assertEquals(0, Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().startsWith("sjrws-server")).count());

		bundle.start();
		await(() -> whiteboard.runtime() != null && whiteboard.status("hello") == 200);
	}

	/** Without a change of the services the runtime is registered once and nothing is started twice. */
	@Test
	void startIsCalm() throws Exception {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		Bundle bundle = whiteboard.reference().getBundle();
		stop(bundle);
		List<Integer> events = new CopyOnWriteArrayList<>();
		ServiceListener listener = e -> events.add(e.getType());
		context.addServiceListener(listener, "(objectClass=" + JakartarsServiceRuntime.class.getName() + ")");
		try {
			bundle.start();
			await(() -> whiteboard.runtime() != null && whiteboard.status("hello") == 200);
			Thread.sleep(500);
		} finally {
			context.removeServiceListener(listener);
		}
		assertEquals(1, Collections.frequency(events, ServiceEvent.REGISTERED), events::toString);
		assertEquals(0, Collections.frequency(events, ServiceEvent.UNREGISTERING), events::toString);
		assertTrue(Collections.frequency(events, ServiceEvent.MODIFIED) <= 1, events::toString);
	}

	@Test
	void transportComesAndGoes() throws Exception {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		Bundle transport = null;
		for (Bundle bundle : context.getBundles()) {
			if (bundle.getSymbolicName().startsWith("org.eclipse.osgitech.sjrws.server.")) {
				transport = bundle;
			}
		}
		transport.stop();
		assertEquals(null, context.getServiceReference(JakartarsServiceRuntime.class));
		transport.start();
		await(() -> whiteboard.runtime() != null && whiteboard.status("hello") == 200);
	}

	private static void stop(Bundle bundle) {
		try {
			bundle.stop();
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}
}
