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

import java.lang.System.Logger.Level;
import java.lang.System.Logger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport.Connector;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.servlet.context.ServletContextHelper;

import jakarta.servlet.Servlet;

/**
 * The servlets of a REST whiteboard. Each application gets a servlet with a context of its own, so the
 * container separates their sessions, chapter 151.2.2. The one at the root stays in the default
 * context, because a context for the root would hide the servlets of others.
 * <p>
 * Only paths below the context path of the whiteboard are claimed, so that the servlets of others in
 * the same HTTP runtime keep theirs.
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

	private static final Logger LOG = System.getLogger(ServletConnector.class.getName());

	/** Makes the names unique for all connectors of this bundle. */
	private static final AtomicInteger COUNTER = new AtomicInteger();

	private final BundleContext context;
	private final RequestLimiter requests;
	private final List<URI> endpoints;
	private final Supplier<List<URI>> current;
	private final Map<String, Object> given;
	/** The path in front of all applications, behind the one of the container. */
	private final String root;
	private final boolean shared;
	/** The path of the container in front of everything here. */
	private final String outer;
	/** Called with another path of the container than the expected one, tells whether it is used from now on. */
	private final Predicate<String> learn;
	private volatile boolean stale;
	private final AtomicBoolean contradiction = new AtomicBoolean();
	/** By the path. Guarded by this, like the three below. */
	private final Map<String, Registration> registrations = new HashMap<>();
	/** The paths which some thread registers right now. */
	private final Set<String> pending = new HashSet<>();
	private Set<String> wanted = Set.of();
	private boolean stopped;

	/**
	 * @param endpoints the addresses of the HTTP runtimes at the start
	 * @param current   their addresses now
	 * @param given     service properties from the configuration
	 * @param root      the context path of the whiteboard, "" for none
	 * @param shared    whether one servlet serves all applications
	 * @param outer     the path of the container as far as it is known, "" for none
	 * @param learn     gets the path which the container really has, if it is another one
	 */
	ServletConnector(BundleContext context, RequestHandler handler, ServerOptions options, List<URI> endpoints,
			Supplier<List<URI>> current, Map<String, Object> given, String root, boolean shared, String outer,
			Predicate<String> learn) {
		this.outer = outer;
		this.learn = learn;
		this.context = context;
		this.requests = new RequestLimiter(handler, options);
		this.endpoints = endpoints;
		this.current = current;
		this.given = Map.copyOf(given);
		this.root = root;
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

	/** The paths of the applications contain the path of the container, and the addresses are published. */
	@Override
	public boolean isStale() {
		return stale || !endpoints.equals(current.get());
	}

	boolean toldAnotherPath() {
		return stale;
	}

	@Override
	public String outerPath() {
		return outer;
	}

	/**
	 * Called by a servlet when the container has added it. Only the container knows its path for sure:
	 * without a network it publishes no address, and the path of a context of others is in no address.
	 *
	 * @param own  the path of the context which was registered for the servlet, "" for none
	 * @param real the path of the context as the container sees it
	 */
	private void told(String own, String real) {
		String told = real.endsWith(own) ? real.substring(0, real.length() - own.length()) : real;
		if (told.equals(outer)) {
			return;
		}
		if (learn.test(told)) {
			// the paths of the applications were built with the wrong one
			stale = true;
		} else if (contradiction.compareAndSet(false, true)) {
			LOG.log(Level.WARNING, "The servlet containers have different paths in front of the applications: \"{0}\" is in use, "
					+ "another one has \"{1}\". The applications can only be reached under the first. Select one container "
					+ "with osgi.http.whiteboard.target or give all the same path", outer, told);
		}
	}

	/**
	 * The paths contain the one of the container, which is the same for all servlets.
	 * <p>
	 * Services are registered and unregistered without the lock: the HTTP whiteboard calls foreign
	 * code and takes its own locks for it.
	 */
	@Override
	public void setApplications(Collection<String> basePaths) {
		// the root answers requests which belong to no application, and must not wait for one
		Set<String> paths = new TreeSet<>(Set.of(root));
		if (!shared) {
			basePaths.forEach(p -> paths.add(p.startsWith(outer) ? p.substring(outer.length()) : p));
		}
		List<Registration> obsolete = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		synchronized (this) {
			if (stopped) {
				return;
			}
			wanted = paths;
			registrations.entrySet().removeIf(e -> !paths.contains(e.getKey()) && obsolete.add(e.getValue()));
			for (String path : paths) {
				if (!registrations.containsKey(path) && pending.add(path)) {
					missing.add(path);
				}
			}
		}
		obsolete.forEach(Registration::remove);
		for (String path : missing) {
			Registration registration = null;
			try {
				registration = register(path);
			} finally {
				// the applications can have changed in the meantime, or the connector was stopped
				boolean keep;
				synchronized (this) {
					pending.remove(path);
					keep = registration != null && !stopped && wanted.contains(path);
					if (keep) {
						registrations.put(path, registration);
					}
				}
				if (!keep && registration != null) {
					registration.remove();
				}
			}
		}
	}

	/**
	 * The names are unique for all whiteboards on an HTTP whiteboard, which would otherwise ignore
	 * all but one of the servlets or contexts with the same name.
	 */
	private Registration register(String path) {
		Hashtable<String, Object> properties = new Hashtable<>();
		String name = "sjrws." + context.getBundle().getBundleId() + "." + COUNTER.incrementAndGet();
		properties.put(PREFIX + "servlet.pattern", "/*");
		properties.put(PREFIX + "servlet.name", name);
		properties.put(PREFIX + "servlet.asyncSupported", true);
		properties.putAll(given);
		if (shared) {
			// the context is the one of others, so only the pattern can keep the servlet to its paths
			properties.put(PREFIX + "servlet.pattern", root + "/*");
		}
		if (path.isEmpty() && !shared) {
			// in the default context a servlet of others on all paths must win, whoever was registered first
			properties.put(Constants.SERVICE_RANKING, Integer.MIN_VALUE);
		}
		if (path.isEmpty() || shared) {
			return new Registration(null, context.registerService(Servlet.class, new RestServlet(requests, real -> told("", real)), properties));
		}
		Hashtable<String, Object> helper = new Hashtable<>(given);
		helper.put(PREFIX + "context.name", name);
		helper.put(PREFIX + "context.path", path);
		ServiceRegistration<ServletContextHelper> own = context.registerService(ServletContextHelper.class, new ServletContextHelper() {
			// the default allows all requests and offers no resources
		}, helper);
		properties.put(PREFIX + "context.select", "(" + PREFIX + "context.name=" + name + ")");
		try {
			return new Registration(own, context.registerService(Servlet.class, new RestServlet(requests, real -> told(path, real)), properties));
		} catch (RuntimeException e) {
			Registration.unregister(own);
			throw e;
		}
	}

	@Override
	public void stop(int graceSeconds) {
		List<Registration> all;
		synchronized (this) {
			stopped = true;
			all = new ArrayList<>(registrations.values());
			registrations.clear();
		}
		all.forEach(Registration::remove);
		requests.awaitIdle(graceSeconds);
	}
}
