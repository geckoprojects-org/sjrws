/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package perf;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;

/**
 * Registers and unregisters a resource and an extension again and again while the server is under load, and
 * measures how long it takes until a request sees each change. The result is the system property perf.churn.
 */
final class Churn implements Runnable {

	/** Comes and goes. */
	@Path("extra")
	public static class Extra {
		@GET
		public String get() {
			return "extra";
		}
	}

	/** Comes and goes. */
	public static class Marker implements ContainerResponseFilter {
		@Override
		public void filter(ContainerRequestContext request, ContainerResponseContext response) {
			response.getHeaders().putSingle("X-Marker", "yes");
		}
	}

	private static final long LIMIT_MILLIS = 20_000;

	private final BundleContext context;
	private final String base;
	private final int rounds;
	private final List<Long> millis = new ArrayList<>();
	private int late;

	Churn(BundleContext context, String base, int rounds) {
		this.context = context;
		this.base = base;
		this.rounds = rounds;
	}

	@Override
	public void run() {
		int before = Integer.getInteger("perf.changes", 0);
		System.setProperty("perf.churn", "running");
		try {
			for (int round = 0; round < rounds; round++) {
				ServiceRegistration<?> resource = change(() -> context.registerService(Extra.class, new Extra(),
						properties("osgi.jakartars.resource")), () -> status("/extra") == 200);
				change(resource, () -> status("/extra") == 404);
				ServiceRegistration<?> extension = change(() -> context.registerService(ContainerResponseFilter.class, new Marker(),
						properties("osgi.jakartars.extension")), () -> marked());
				change(extension, () -> !marked());
			}
			Thread.sleep(500);
			List<Long> sorted = new ArrayList<>(millis);
			Collections.sort(sorted);
			System.setProperty("perf.churn", "changes=" + millis.size() + " runtimeChanges=" + (Integer.getInteger("perf.changes", 0) - before)
					+ " lagMs: median=" + sorted.get(sorted.size() / 2) + " p90=" + sorted.get(sorted.size() * 9 / 10) + " max="
					+ sorted.get(sorted.size() - 1) + " notSeenIn" + LIMIT_MILLIS + "ms=" + late);
		} catch (InterruptedException | RuntimeException e) {
			System.setProperty("perf.churn", "failed after " + millis.size() + " changes: " + e);
		}
	}

	private static Dictionary<String, Object> properties(String kind) {
		Dictionary<String, Object> result = new Hashtable<>();
		result.put(kind, true);
		return result;
	}

	private interface Registration {
		ServiceRegistration<?> register();
	}

	private ServiceRegistration<?> change(Registration action, BooleanSupplier seen) throws InterruptedException {
		long start = System.nanoTime();
		ServiceRegistration<?> result = action.register();
		await(start, seen);
		return result;
	}

	private void change(ServiceRegistration<?> registration, BooleanSupplier seen) throws InterruptedException {
		long start = System.nanoTime();
		registration.unregister();
		await(start, seen);
	}

	private void await(long start, BooleanSupplier seen) throws InterruptedException {
		while (!seen.getAsBoolean()) {
			if (System.nanoTime() - start > LIMIT_MILLIS * 1_000_000) {
				late++;
				break;
			}
			Thread.sleep(1);
		}
		millis.add((System.nanoTime() - start) / 1_000_000);
	}

	private boolean marked() {
		HttpURLConnection connection = open("/perf/hello/x");
		try {
			return "yes".equals(connection.getHeaderField("X-Marker"));
		} finally {
			connection.disconnect();
		}
	}

	private int status(String path) {
		HttpURLConnection connection = open(path);
		try {
			return connection.getResponseCode();
		} catch (IOException e) {
			return -1;
		} finally {
			// otherwise the connections of this class stay open and count as idle ones of the server
			connection.disconnect();
		}
	}

	private HttpURLConnection open(String path) {
		try {
			HttpURLConnection connection = (HttpURLConnection) URI.create(base + path).toURL().openConnection();
			connection.setConnectTimeout(2000);
			connection.setReadTimeout(5000);
			return connection;
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
