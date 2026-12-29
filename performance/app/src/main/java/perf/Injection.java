/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package perf;

import java.util.Dictionary;
import java.util.Hashtable;
import java.util.Set;
import java.util.function.Supplier;

import org.osgi.framework.BundleContext;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Application;

/** Two resources which SJRWS creates for each request, with and without a service for @Inject. */
final class Injection {

	private static final String SERVICE = "(perf=injected)";

	/** Without a service. */
	@Path("plain")
	public static class Plain {
		@GET
		public String get() {
			return "value";
		}
	}

	/** Gets the service from the registry for each request, and gives it back. */
	@Path("injected")
	public static class Injected {
		@Inject
		@Named(SERVICE)
		Supplier<String> service;

		@GET
		public String get() {
			return service.get();
		}
	}

	private Injection() {
	}

	static void register(BundleContext context) {
		Dictionary<String, Object> service = new Hashtable<>();
		service.put("perf", "injected");
		context.registerService(Supplier.class, () -> "value", service);
		Dictionary<String, Object> application = new Hashtable<>();
		application.put("osgi.jakartars.application.base", "/inject");
		context.registerService(Application.class, new Application() {
			@Override
			public Set<Class<?>> getClasses() {
				return Set.of(Plain.class, Injected.class);
			}
		}, application);
	}
}
