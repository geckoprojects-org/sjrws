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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Collections;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.gecko.sjrws.runtime.dto.FailedApplicationMessageDTO;
import org.gecko.sjrws.runtime.dto.FailedExtensionMessageDTO;
import org.gecko.sjrws.runtime.dto.FailedResourceMessageDTO;
import org.gecko.sjrws.tests.Resources.BrokenConverters;
import org.gecko.sjrws.tests.Resources.BrokenMapper;
import org.gecko.sjrws.tests.Resources.Converted;
import org.gecko.sjrws.tests.Resources.EmptyApplication;
import org.gecko.sjrws.tests.Resources.Events;
import org.gecko.sjrws.tests.Resources.Hello;
import org.gecko.sjrws.tests.Resources.Other;
import org.gecko.sjrws.tests.Resources.Prefix;
import org.gecko.sjrws.tests.Resources.SelfRemoving;
import org.gecko.sjrws.tests.Resources.Slow;
import org.gecko.sjrws.tests.Resources.Suspending;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceFactory;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.test.common.annotation.InjectBundleContext;

import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ext.WriterInterceptor;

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

	/**
	 * Changes of other applications do not touch an application which stays as it is: the whiteboard
	 * neither gets its services again nor gives them back (jakartarest-osgi issue 93). A bundle would
	 * otherwise see its application and its resources being created anew for no reason of its own.
	 */
	@Test
	void unchangedApplicationKeepsItsServicesWhileOthersChange() {
		AtomicInteger gets = new AtomicInteger();
		AtomicInteger ungets = new AtomicInteger();
		whiteboard.register(Application.class, new PrototypeServiceFactory<Application>() {

			@Override
			public Application getService(Bundle bundle, ServiceRegistration<Application> registration) {
				gets.incrementAndGet();
				return new EmptyApplication();
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Application> registration, Application service) {
				ungets.incrementAndGet();
			}
		}, with(Map.of(), "osgi.jakartars.application.base", "/one", "osgi.jakartars.name", "one"));
		whiteboard.register(Hello.class.getName(), new ServiceFactory<Hello>() {

			@Override
			public Hello getService(Bundle bundle, ServiceRegistration<Hello> registration) {
				gets.incrementAndGet();
				return new Hello("one");
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Hello> registration, Hello service) {
				ungets.incrementAndGet();
			}
		}, with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		whiteboard.add(Application.class, new EmptyApplication(),
				with(Map.of(), "osgi.jakartars.application.base", "/two", "osgi.jakartars.name", "two"));
		await(() -> whiteboard.status("one/hello") == 200);
		int getsBefore = gets.get();
		int ungetsBefore = ungets.get();
		assertTrue(getsBefore >= 2, () -> "application and resource must have been obtained: " + getsBefore);

		for (int i = 0; i < 10; i++) {
			ServiceRegistration<Other> inDefault = whiteboard.add(Other.class, new Other(), RESOURCE);
			ServiceRegistration<Other> inTwo = whiteboard.add(Other.class, new Other(),
					with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=two)"));
			ServiceRegistration<WriterInterceptor> extension = whiteboard.add(WriterInterceptor.class, new Prefix("x"),
					with(EXTENSION, "osgi.jakartars.application.select", "(osgi.jakartars.name=two)"));
			assertEquals("xother", whiteboard.get("two/other").body());
			assertEquals("one", whiteboard.get("one/hello").body());
			for (ServiceRegistration<?> registration : List.of(extension, inTwo, inDefault)) {
				long before = whiteboard.changeCount();
				registration.unregister();
				await(() -> whiteboard.changeCount() > before);
			}
		}
		assertEquals("one", whiteboard.get("one/hello").body());
		assertEquals(getsBefore, gets.get(), "services of the unchanged application were obtained again");
		assertEquals(ungetsBefore, ungets.get(), "services of the unchanged application were given back");
		// and the counters do count: a change of the application itself is seen
		whiteboard.add(Other.class, new Other(), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		assertEquals("other", whiteboard.get("one/other").body());
		assertTrue(gets.get() > getsBefore, "a change of the application itself must obtain its services again");
	}

	/**
	 * An application cannot be set up again while one of its requests runs (jakartarest-osgi issue 70):
	 * the running request ends with its own response, new requests do not reach the locked application,
	 * and it comes back when the cause is gone.
	 */
	@Test
	void failedChangeOfAnApplicationDoesNotBreakItsRunningRequest() throws Exception {
		whiteboard.add(Application.class, new EmptyApplication(), with(Map.of(), "osgi.jakartars.application.base", "/one",
				"osgi.jakartars.name", "one"));
		Slow slow = new Slow();
		whiteboard.add(Slow.class, slow, with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		CompletableFuture<HttpResponse<String>> response = whiteboard.getAsync("one/slow");
		slow.entered.await();

		Feature feature = features -> {
			throw new IllegalStateException("cannot be configured");
		};
		ServiceRegistration<Feature> broken = whiteboard.register(Feature.class, feature,
				with(EXTENSION, "osgi.jakartars.name", "broken", "osgi.jakartars.application.select", "(osgi.jakartars.name=one)"));
		await(() -> whiteboard.status("one/hello") == 404);
		assertEquals(1, whiteboard.runtime().getRuntimeDTO().failedApplicationDTOs.length);
		assertFalse(response.isDone(), "the running request must not be ended by the failed change");
		slow.release.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS).body());

		broken.unregister();
		await(() -> whiteboard.status("one/hello") == 200);
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedApplicationDTOs.length);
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

	/** A listener may read the state as soon as it sees the service. */
	@Test
	void runtimeCanBeReadWhileItIsRegistered() throws Exception {
		Bundle bundle = whiteboard.reference().getBundle();
		stop(bundle);
		List<Object> results = new CopyOnWriteArrayList<>();
		ServiceListener listener = e -> {
			if (e.getType() == ServiceEvent.REGISTERED) {
				try {
					@SuppressWarnings("unchecked")
					ServiceReference<JakartarsServiceRuntime> reference = (ServiceReference<JakartarsServiceRuntime>) e
							.getServiceReference();
					results.add(context.getService(reference).getRuntimeDTO().serviceDTO.id);
				} catch (RuntimeException failure) {
					results.add(failure);
				}
			}
		};
		context.addServiceListener(listener, "(objectClass=" + JakartarsServiceRuntime.class.getName() + ")");
		try {
			bundle.start();
			// the service can be found before the listener has run
			await(() -> !results.isEmpty() && whiteboard.runtime() != null);
		} finally {
			context.removeServiceListener(listener);
		}
		assertEquals(List.of(whiteboard.reference().getProperty("service.id")), results);
	}

	/** A filter can select the whiteboard by a property which only exists once the runtime service is registered. */
	@Test
	void nothingIsReachableBeforeAllPropertiesOfTheRuntimeAreKnown() throws Exception {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		ContainerRequestFilter login = request -> request.abortWith(Response.status(401).build());
		whiteboard.add(ContainerRequestFilter.class, login, with(EXTENSION, "osgi.jakartars.whiteboard.target",
				"(objectClass=" + JakartarsServiceRuntime.class.getName() + ")"));
		assertEquals(401, whiteboard.status("hello"));
		Bundle bundle = whiteboard.reference().getBundle();
		stop(bundle);
		List<Integer> statuses = new CopyOnWriteArrayList<>();
		// called by the whiteboard itself, so this is exactly what a client can get at that moment
		ServiceListener listener = e -> {
			if (e.getType() != ServiceEvent.UNREGISTERING) {
				String endpoint = ((String[]) e.getServiceReference().getProperty("osgi.jakartars.endpoint"))[0];
				try (HttpClient client = HttpClient.newHttpClient()) {
					statuses.add(client.send(HttpRequest.newBuilder(URI.create(endpoint + "hello")).build(), BodyHandlers.discarding())
							.statusCode());
				} catch (IOException failure) {
					statuses.add(-1);
				} catch (InterruptedException failure) {
					Thread.currentThread().interrupt();
				}
			}
		};
		context.addServiceListener(listener, "(objectClass=" + JakartarsServiceRuntime.class.getName() + ")");
		try {
			bundle.start();
			await(() -> statuses.contains(401));
		} finally {
			context.removeServiceListener(listener);
		}
		assertFalse(statuses.contains(200), statuses::toString);
	}

	/** Getting a service activates a delayed component, so it must not happen for nothing. */
	@Test
	void serviceWithoutApplicationIsNotObtainedAgain() {
		AtomicInteger gets = new AtomicInteger();
		AtomicInteger ungets = new AtomicInteger();
		long before = whiteboard.changeCount();
		ServiceRegistration<?> unused = context.registerService(Hello.class.getName(), new ServiceFactory<Hello>() {

			@Override
			public Hello getService(Bundle bundle, ServiceRegistration<Hello> registration) {
				gets.incrementAndGet();
				return new Hello("unused");
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Hello> registration, Hello service) {
				ungets.incrementAndGet();
			}
		}, new Hashtable<>(with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=nope)")));
		try {
			await(() -> whiteboard.changeCount() > before);
			for (int i = 0; i < 5; i++) {
				whiteboard.add(WriterInterceptor.class, new Prefix("x"), with(EXTENSION, "osgi.jakartars.name", "p" + i));
			}
			// once, to learn its type
			assertEquals(1, gets.get());
			assertEquals(1, ungets.get());
		} finally {
			unused.unregister();
		}
	}

	@Test
	void brokenExtensionOnlyFailsItself() {
		for (String name : List.of("one", "two")) {
			whiteboard.add(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/" + name, "osgi.jakartars.name", name));
		}
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=*)"));
		whiteboard.add(ExceptionMapper.class, new BrokenMapper(),
				with(EXTENSION, "osgi.jakartars.name", "mapper", "osgi.jakartars.application.select", "(osgi.jakartars.name=*)"));
		RuntimeDTO state = whiteboard.runtime().getRuntimeDTO();
		assertEquals(0, state.failedApplicationDTOs.length);
		assertEquals(1, state.failedExtensionDTOs.length);
		assertEquals("mapper", state.failedExtensionDTOs[0].name);
		assertEquals(DTOConstants.FAILURE_REASON_VALIDATION_FAILED, state.failedExtensionDTOs[0].failureReason);
		String message = ((FailedExtensionMessageDTO) state.failedExtensionDTOs[0]).message;
		assertTrue(message.contains("boom"), message);
		for (String path : List.of("hello", "one/hello", "two/hello")) {
			assertEquals(200, whiteboard.status(path), path);
		}
	}

	/** The default application has no service which could be blamed, and the whiteboard has to go on. */
	@Test
	void brokenExtensionOfTheDefaultApplicationDoesNotStopTheWhiteboard() {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		ServiceRegistration<?> broken = whiteboard.add(ExceptionMapper.class, new BrokenMapper(),
				with(EXTENSION, "osgi.jakartars.name", "mapper"));
		assertEquals(200, whiteboard.status("hello"));
		assertEquals(1, whiteboard.runtime().getRuntimeDTO().failedExtensionDTOs.length);
		// something that has nothing to do with it
		whiteboard.add(Application.class, new EmptyApplication(),
				with(Map.of(), "osgi.jakartars.application.base", "/other", "osgi.jakartars.name", "other"));
		whiteboard.add(Other.class, new Other(), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=other)"));
		assertEquals(200, whiteboard.status("other/other"));
		broken.unregister();
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedExtensionDTOs.length);
		assertEquals(200, whiteboard.status("hello"));
	}

	/** Every attempt to set up an application gets its services, also those which fail. */
	@Test
	void brokenExtensionLeavesNoServiceInUse() {
		AtomicInteger open = new AtomicInteger();
		whiteboard.add(ExceptionMapper.class, new BrokenMapper(),
				with(EXTENSION, "osgi.jakartars.name", "mapper", "osgi.jakartars.application.select", "(osgi.jakartars.name=*)"));
		long before = whiteboard.changeCount();
		ServiceRegistration<Application> application = whiteboard.register(Application.class, new PrototypeServiceFactory<Application>() {

			@Override
			public Application getService(Bundle bundle, ServiceRegistration<Application> registration) {
				open.incrementAndGet();
				return new EmptyApplication();
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Application> registration, Application service) {
				open.decrementAndGet();
			}
		}, with(Map.of(), "osgi.jakartars.application.base", "/other", "osgi.jakartars.name", "other"));
		await(() -> whiteboard.changeCount() > before);
		for (int i = 0; i < 3; i++) {
			whiteboard.add(WriterInterceptor.class, new Prefix("x"), with(EXTENSION, "osgi.jakartars.name", "p" + i,
					"osgi.jakartars.application.select", "(osgi.jakartars.name=other)"));
		}
		assertEquals(1, whiteboard.runtime().getRuntimeDTO().applicationDTOs.length);
		await(() -> open.get() == 1);
		long seconds = secondsFor(application::unregister);
		assertTrue(seconds < 2, () -> "took " + seconds);
		assertEquals(0, open.get());
	}

	/** Names are unique, so a filter can lose its name to a service with a higher ranking. */
	@Test
	void filterWhichLosesItsNameLocksItsApplication() {
		whiteboard.add(Hello.class, new Hello("secret"), RESOURCE);
		ContainerRequestFilter login = request -> request.abortWith(Response.status(401).build());
		whiteboard.add(ContainerRequestFilter.class, login, with(EXTENSION, "osgi.jakartars.name", "auth"));
		assertEquals(401, whiteboard.status("hello"));
		ServiceRegistration<Other> other = whiteboard.add(Other.class, new Other(),
				with(RESOURCE, "osgi.jakartars.name", "auth", "service.ranking", 1));
		assertEquals(404, whiteboard.status("hello"));
		RuntimeDTO state = whiteboard.runtime().getRuntimeDTO();
		assertEquals(DTOConstants.FAILURE_REASON_DUPLICATE_NAME, state.failedExtensionDTOs[0].failureReason);
		assertEquals(1, state.failedApplicationDTOs.length);
		String message = ((FailedApplicationMessageDTO) state.failedApplicationDTOs[0]).message;
		assertTrue(message.contains("locked") && message.contains("\"auth\""), message);
		other.unregister();
		assertEquals(401, whiteboard.status("hello"));
	}

	/** The application is unregistered while an update is between two looks at it. */
	@Test
	void applicationCanGoWhileTheWhiteboardWorks() throws Exception {
		CountDownLatch inspecting = new CountDownLatch(1);
		AtomicBoolean registered = new AtomicBoolean();
		CountDownLatch gone = new CountDownLatch(1);
		// is asked by every update, after the application with the higher ranking
		whiteboard.register(Hello.class, new PrototypeServiceFactory<Hello>() {

			@Override
			public Hello getService(Bundle bundle, ServiceRegistration<Hello> registration) {
				if (registered.get()) {
					inspecting.countDown();
					try {
						gone.await(5, TimeUnit.SECONDS);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
				return null;
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Hello> registration, Hello service) {
				// nothing to do
			}
		}, RESOURCE);
		await(() -> whiteboard.runtime().getRuntimeDTO().failedResourceDTOs.length == 1);
		List<LogRecord> failures = new CopyOnWriteArrayList<>();
		Handler handler = new Handler() {

			@Override
			public void publish(LogRecord record) {
				if (record.getThrown() != null) {
					failures.add(record);
				}
			}

			@Override
			public void flush() {
				// nothing is buffered
			}

			@Override
			public void close() {
				// nothing is open
			}
		};
		Logger log = Logger.getLogger("org.gecko.sjrws.osgi.UpdateWorker");
		log.addHandler(handler);
		try {
			registered.set(true);
			ServiceRegistration<Application> application = whiteboard.register(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/gone", "osgi.jakartars.name", "gone", "service.ranking", 5));
			assertTrue(inspecting.await(5, TimeUnit.SECONDS));
			CompletableFuture<Void> unregister = CompletableFuture.runAsync(application::unregister);
			// the whiteboard has seen that it goes
			await(() -> unregister.isDone() || !isUsed(application));
			gone.countDown();
			// waits for the update
			unregister.get(8, TimeUnit.SECONDS);
		} finally {
			gone.countDown();
			log.removeHandler(handler);
		}
		assertEquals(List.of(), failures.stream().map(r -> String.valueOf(r.getThrown())).toList());
	}

	/** An extension which only fails together with a resource works again without it. */
	@Test
	void failureIsForgottenWhenItsCauseIsGone() {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		whiteboard.add(ParamConverterProvider.class, new BrokenConverters(), with(EXTENSION, "osgi.jakartars.name", "converters"));
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedExtensionDTOs.length);
		ServiceRegistration<Converted> resource = whiteboard.add(Converted.class, new Converted(), RESOURCE);
		RuntimeDTO state = whiteboard.runtime().getRuntimeDTO();
		assertEquals(1, state.failedExtensionDTOs.length);
		assertEquals("converters", state.failedExtensionDTOs[0].name);
		assertEquals(0, state.failedResourceDTOs.length);
		assertEquals(200, whiteboard.status("hello"));
		resource.unregister();
		assertEquals(0, whiteboard.runtime().getRuntimeDTO().failedExtensionDTOs.length);
	}

	/** Like the framework does it for the properties of services. */
	@Test
	void filtersIgnoreTheCaseOfPropertyNames() {
		whiteboard.add(Application.class, new EmptyApplication(),
				with(Map.of(), "osgi.jakartars.application.base", "/one", "osgi.jakartars.name", "one", "kind", "internal"));
		whiteboard.add(Hello.class, new Hello("a"), with(RESOURCE, "osgi.jakartars.application.select", "(&(Kind=internal)(OSGI.jakartars.NAME=one))"));
		assertEquals(200, whiteboard.status("one/hello"));
	}

	@Test
	void stoppingTheBundleLeavesNothingBehind() throws Exception {
		ServiceRegistration<Hello> registration = whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		Events events = new Events();
		whiteboard.add(Events.class, events, RESOURCE);
		CompletableFuture<HttpResponse<String>> stream = whiteboard.getAsync("events");
		events.entered.await();
		Bundle bundle = whiteboard.reference().getBundle();
		URI address = URI.create(whiteboard.endpoint());
		// in a servlet container the requests run in the threads of the container
		assertEquals(isServlet(), serverThreads().isEmpty(), "the test does not find the threads of the server");

		try {
			assertTrue(secondsFor(() -> stop(bundle)) < 3);
			stream.handle((r, e) -> null).get(5, TimeUnit.SECONDS);
			assertEquals(null, context.getServiceReference(JakartarsServiceRuntime.class));
			assertEquals(null, registration.getReference().getUsingBundles());
			await(() -> serverThreads().isEmpty());
			if (!isServlet()) {
				assertThrows(ConnectException.class, () -> new Socket(address.getHost(), address.getPort()).close());
			}
		} finally {
			bundle.start();
		}
		await(() -> whiteboard.runtime() != null && whiteboard.status("hello") == 200);
	}

	/** The framework releases the services of a stopped bundle, so the whiteboard has to end while its bundle is active. */
	@Test
	void whiteboardReturnsItsServices() throws Exception {
		ServiceRegistration<Hello> registration = whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		assertEquals(200, whiteboard.status("hello"));
		Bundle bundle = whiteboard.reference().getBundle();
		assertTrue(isUsed(registration));
		ServiceReference<ConfigurationAdmin> admin = context.getServiceReference(ConfigurationAdmin.class);
		Configuration configuration = context.getService(admin).getConfiguration("org.gecko.sjrws.whiteboard", "?");
		Dictionary<String, Object> properties = configuration.getProperties();
		configuration.delete();
		try {
			await(() -> whiteboard.runtime() == null);
			await(() -> bundle.getServicesInUse() == null);
			assertEquals(Bundle.ACTIVE, bundle.getState());
		} finally {
			context.getService(admin).getConfiguration("org.gecko.sjrws.whiteboard", "?").update(properties);
			context.ungetService(admin);
			await(() -> whiteboard.runtime() != null && whiteboard.status("hello") == 200);
		}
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
			if (bundle.getSymbolicName().startsWith("org.gecko.sjrws.server.")) {
				transport = bundle;
			}
		}
		transport.stop();
		assertEquals(null, context.getServiceReference(JakartarsServiceRuntime.class));
		transport.start();
		await(() -> whiteboard.runtime() != null && whiteboard.status("hello") == 200);
	}

	private boolean isServlet() {
		return List.of(context.getBundles()).stream().anyMatch(b -> b.getSymbolicName().equals("org.gecko.sjrws.server.servlet"));
	}

	private static List<String> serverThreads() {
		try {
			return SjrwsThreads.running("sjrws").stream().filter(name -> !name.startsWith("sjrws-client")).toList();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static boolean isUsed(ServiceRegistration<?> registration) {
		try {
			return registration.getReference().getUsingBundles() != null;
		} catch (IllegalStateException e) {
			// unregistered
			return false;
		}
	}

	private static void stop(Bundle bundle) {
		try {
			bundle.stop();
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}
}
