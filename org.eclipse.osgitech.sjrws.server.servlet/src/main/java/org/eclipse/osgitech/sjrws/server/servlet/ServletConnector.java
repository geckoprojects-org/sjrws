/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.servlet;

import java.net.URI;
import java.util.Collection;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport.Connector;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.servlet.context.ServletContextHelper;

import jakarta.servlet.Servlet;

/**
 * The servlets of a REST whiteboard. Each application gets a servlet with a context of its own, so the
 * container separates their sessions, chapter 151.2.2. The one at the root stays in the default
 * context, because a context for the root would hide the servlets of others.
 */
final class ServletConnector implements Connector {

	private static final String PREFIX = WhiteboardTransport.PREFIX;

	/** The context can be {@code null}. */
	private record Registration(ServiceRegistration<ServletContextHelper> context, ServiceRegistration<Servlet> servlet) {

		void remove() {
			unregister(servlet);
			if (context != null) {
				unregister(context);
			}
		}

		private static void unregister(ServiceRegistration<?> registration) {
			try {
				registration.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
			}
		}
	}

	private final BundleContext context;
	private final RequestLimiter requests;
	private final List<URI> endpoints;
	private final Map<String, Object> given;
	private final boolean shared;
	/** By the path. Guarded by this. */
	private final Map<String, Registration> registrations = new HashMap<>();
	private int count;

	/**
	 * @param given  service properties from the configuration
	 * @param shared whether one servlet serves all applications
	 */
	ServletConnector(BundleContext context, RequestHandler handler, ServerOptions options, List<URI> endpoints,
			Map<String, Object> given, boolean shared) {
		this.context = context;
		this.requests = new RequestLimiter(handler, options);
		this.endpoints = endpoints;
		this.given = Map.copyOf(given);
		this.shared = shared;
	}

	@Override
	public int port() {
		return endpoints.isEmpty() ? -1 : endpoints.get(0).getPort();
	}

	@Override
	public List<URI> endpoints() {
		return endpoints;
	}

	/** The paths contain the one of the container, which is the same for all servlets. */
	@Override
	public synchronized void setApplications(Collection<String> basePaths) {
		String outer = endpoints.isEmpty() ? "" : withoutSlash(endpoints.get(0).getPath());
		// the root answers requests which belong to no application, and must not wait for one
		Set<String> wanted = new TreeSet<>(Set.of(""));
		if (!shared) {
			basePaths.forEach(p -> wanted.add(p.startsWith(outer) ? p.substring(outer.length()) : p));
		}
		wanted.forEach(p -> registrations.computeIfAbsent(p, this::register));
		registrations.entrySet().removeIf(e -> {
			boolean remove = !wanted.contains(e.getKey());
			if (remove) {
				e.getValue().remove();
			}
			return remove;
		});
	}

	private static String withoutSlash(String path) {
		return path == null ? "" : path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
	}

	private Registration register(String path) {
		Hashtable<String, Object> properties = new Hashtable<>();
		String name = path.isEmpty() ? "sjrws" : "sjrws." + ++count;
		properties.put(PREFIX + "servlet.pattern", "/*");
		properties.put(PREFIX + "servlet.name", name);
		properties.put(PREFIX + "servlet.asyncSupported", true);
		properties.putAll(given);
		if (path.isEmpty()) {
			return new Registration(null, context.registerService(Servlet.class, new RestServlet(requests), properties));
		}
		Hashtable<String, Object> helper = new Hashtable<>(given);
		helper.put(PREFIX + "context.name", name);
		helper.put(PREFIX + "context.path", path);
		ServiceRegistration<ServletContextHelper> own = context.registerService(ServletContextHelper.class, new ServletContextHelper() {
			// the default allows all requests and offers no resources
		}, helper);
		properties.put(PREFIX + "context.select", "(" + PREFIX + "context.name=" + name + ")");
		return new Registration(own, context.registerService(Servlet.class, new RestServlet(requests), properties));
	}

	@Override
	public void stop(int graceSeconds) {
		synchronized (this) {
			registrations.values().forEach(Registration::remove);
			registrations.clear();
		}
		requests.awaitIdle(graceSeconds);
	}
}
