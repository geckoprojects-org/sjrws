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

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.osgi.framework.BundleContext;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.util.tracker.ServiceTracker;

/** Registers services and sends requests. Everything is cleaned up when it is closed. */
final class WhiteboardFixture implements AutoCloseable {

	static final Map<String, Object> RESOURCE = Map.of("osgi.jakartars.resource", true);
	static final Map<String, Object> EXTENSION = Map.of("osgi.jakartars.extension", true);

	private static final AtomicInteger GENERATION = new AtomicInteger();

	private final BundleContext context;
	private final List<ServiceRegistration<?>> registrations = new ArrayList<>();
	private final ServiceTracker<JakartarsServiceRuntime, JakartarsServiceRuntime> runtimes;
	private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(Duration.ofSeconds(5)).build();

	WhiteboardFixture(BundleContext context) throws InterruptedException {
		this.context = context;
		runtimes = new ServiceTracker<>(context, JakartarsServiceRuntime.class, null);
		runtimes.open();
		assertNotNull(runtimes.waitForService(10_000), "The whiteboard is not available");
	}

	@Override
	public void close() {
		for (ServiceRegistration<?> registration : registrations) {
			unregister(registration);
		}
		runtimes.close();
		http.shutdownNow();
	}

	static void unregister(ServiceRegistration<?> registration) {
		try {
			registration.unregister();
		} catch (IllegalStateException e) {
			// done by the test
		}
	}

	JakartarsServiceRuntime runtime() {
		return runtimes.getService();
	}

	ServiceReference<JakartarsServiceRuntime> reference() {
		return runtimes.getServiceReference();
	}

	long changeCount() {
		return (Long) reference().getProperty("service.changecount");
	}

	/** Without waiting for the whiteboard. */
	<T> ServiceRegistration<T> register(Class<? super T> type, T service, Map<String, Object> properties) {
		@SuppressWarnings("unchecked")
		ServiceRegistration<T> result = (ServiceRegistration<T>) context.registerService(type, service, new Hashtable<>(properties));
		registrations.add(result);
		return result;
	}

	<T> ServiceRegistration<T> register(Class<? super T> type, PrototypeServiceFactory<T> factory, Map<String, Object> properties) {
		@SuppressWarnings("unchecked")
		ServiceRegistration<T> result = (ServiceRegistration<T>) context.registerService(type.getName(), factory,
				new Hashtable<>(properties));
		registrations.add(result);
		return result;
	}

	/** A service whose type this bundle does not know. */
	ServiceRegistration<?> register(String type, Object service, Map<String, Object> properties) {
		ServiceRegistration<?> result = context.registerService(type, service, new Hashtable<>(properties));
		registrations.add(result);
		return result;
	}

	/** Registers the service and waits until the whiteboard has processed it. */
	<T> ServiceRegistration<T> add(Class<? super T> type, T service, Map<String, Object> properties) {
		long before = changeCount();
		ServiceRegistration<T> result = register(type, service, properties);
		await(() -> changeCount() > before);
		return result;
	}

	static Map<String, Object> with(Map<String, Object> properties, Object... more) {
		Hashtable<String, Object> result = new Hashtable<>(properties);
		for (int i = 0; i < more.length; i += 2) {
			result.put(more[i].toString(), more[i + 1]);
		}
		return result;
	}

	static void await(BooleanSupplier condition) {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!condition.getAsBoolean()) {
			if (System.nanoTime() > end) {
				throw new AssertionError("The expected state was not reached in time");
			}
			try {
				Thread.sleep(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError(e);
			}
		}
	}

	/**
	 * Replaces the configuration of the whiteboard and waits until the server runs with it. The
	 * whiteboard publishes properties it does not know at its runtime service, which shows that.
	 */
	void configure(ConfigurationAdmin configurations, Map<String, Object> properties) throws IOException {
		Integer generation = GENERATION.incrementAndGet();
		update(configurations, with(properties, "test.generation", generation));
		await(() -> reference() != null && generation.equals(reference().getProperty("test.generation")));
	}

	/** Replaces the configuration of the whiteboard without waiting for it. */
	static void update(ConfigurationAdmin configurations, Map<String, Object> properties) throws IOException {
		configurations.getConfiguration("org.eclipse.osgitech.sjrws.whiteboard", "?")
				.update(new Hashtable<>(with(Map.of("sjrws.port", 0), properties.entrySet().stream()
						.flatMap(e -> Stream.of(e.getKey(), e.getValue())).toArray())));
	}

	String endpoint() {
		return ((String[]) reference().getProperty("osgi.jakartars.endpoint"))[0];
	}

	private HttpRequest request(String path) {
		return HttpRequest.newBuilder(URI.create(endpoint() + path)).timeout(Duration.ofSeconds(20)).build();
	}

	HttpResponse<String> get(String path) {
		try {
			return http.send(request(path), BodyHandlers.ofString());
		} catch (IOException e) {
			throw new AssertionError(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AssertionError(e);
		}
	}

	CompletableFuture<HttpResponse<String>> getAsync(String path) {
		return http.sendAsync(request(path), BodyHandlers.ofString());
	}

	int status(String path) {
		return get(path).statusCode();
	}
}
