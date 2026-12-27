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

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.UnavailableException;
import org.eclipse.osgitech.sjrws.spi.Settings;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;

/** Adds servlets to the Servlet Whiteboard, chapter 140. Host, port and TLS are those of its server. */
final class WhiteboardTransport extends ServletTransport {

	private static final Logger LOG = System.getLogger(WhiteboardTransport.class.getName());

	static final String PREFIX = "osgi.http.whiteboard.";
	private static final String TARGET = PREFIX + "target";
	private static final String CONTEXT_PATH = "sjrws.context.path";

	private final BundleContext context;
	private final WhiteboardTransports runtimes;

	WhiteboardTransport(BundleContext context, WhiteboardTransports runtimes) {
		this.context = context;
		this.runtimes = runtimes;
	}

	/**
	 * @throws UnavailableException if the options ask for TLS, which only the container can offer, or
	 *                              if no HTTP runtime is selected by them
	 */
	@Override
	public Connector start(RequestHandler handler, ServerOptions options) throws UnavailableException {
		Map<String, Object> all = options.properties();
		List<String> tls = all.keySet().stream().filter(n -> n.startsWith(ServerOptions.TLS)).sorted().toList();
		if (options.tls() != null || !tls.isEmpty()) {
			// nobody may believe that these settings protect the applications
			throw new UnavailableException("The configuration contains " + (tls.isEmpty() ? ServerOptions.TLS + "*" : String.join(", ", tls))
					+ ", but in a Servlet Whiteboard only the servlet container decides about TLS and client certificates. "
					+ "So no application is started and there is no JakartarsServiceRuntime. Remove these properties and "
					+ "configure TLS in the container, for Apache Felix HTTP with org.apache.felix.https.*");
		}
		// the target or the context can be selected in the configuration of the REST whiteboard
		Hashtable<String, Object> properties = new Hashtable<>();
		all.forEach((name, value) -> {
			if (name.startsWith(PREFIX)) {
				properties.put(name, value);
			}
		});
		Filter target = target(all.get(TARGET));
		Supplier<List<URI>> current = () -> samePath(runtimes.endpoints(target), false);
		List<URI> endpoints = samePath(runtimes.endpoints(target), true);
		if (runtimes.selects(target) && endpoints.isEmpty()) {
			// a computer or container without a network: the container listens, but has no address to publish
			LOG.log(Level.INFO, "The HTTP runtime publishes no address in osgi.http.endpoint, which is usual without a network "
					+ "interface besides loopback. The applications are served by it, but osgi.jakartars.endpoint is empty "
					+ "until it publishes an address");
		} else if (endpoints.isEmpty()) {
			throw new UnavailableException(target == null
					? "There is no HttpServiceRuntime service yet. So no application can be reached "
							+ "and there is no JakartarsServiceRuntime, until there is one. Check that the servlet container is started"
					: "No HttpServiceRuntime service matches the filter in " + TARGET
							+ " of the configuration. So no application can be reached and there is no JakartarsServiceRuntime, "
							+ "until such a runtime appears. Compare the filter with the service properties of the "
							+ "HttpServiceRuntime services, or remove it to use every HTTP runtime");
		}
		boolean shared = new Settings(all, "sjrws.").flag("session.shared", false);
		boolean given = properties.containsKey(PREFIX + "context.select");
		if (shared) {
			LOG.log(Level.INFO, "All applications share their sessions, because sjrws.session.shared is set");
		} else if (given) {
			LOG.log(Level.INFO, "All applications share the sessions of the context which is selected by {0}context.select", PREFIX);
		}
		Object path = all.get(CONTEXT_PATH);
		// what the container says about its path counts, the published addresses can be missing or lack a part of it
		String key = all.get(TARGET) + " " + properties.get(PREFIX + "context.select");
		String root = path == null ? "" : ApplicationHandler.normalizeBase(path.toString());
		ServletConnector result = connector(handler, options, endpoints, current, properties, root, shared || given, key);
		if (result.toldAnotherPath()) {
			// the container has told its path while the first servlet was added, so nobody has used the wrong one
			result.stop(0);
			result = connector(handler, options, endpoints, current, properties, root, shared || given, key);
		}
		return result;
	}

	private ServletConnector connector(RequestHandler handler, ServerOptions options, List<URI> endpoints,
			Supplier<List<URI>> current, Map<String, Object> properties, String root, boolean shared, String key) {
		String told = runtimes.outerPath(key);
		ServletConnector result = new ServletConnector(context, handler, options, endpoints, current, properties, root, shared,
				told != null ? told : endpoints.isEmpty() ? "" : ApplicationHandler.normalizeBase(endpoints.get(0).getPath()),
				seen -> runtimes.learnOuterPath(key, seen));
		result.setApplications(List.of());
		return result;
	}

	private static Filter target(Object value) throws UnavailableException {
		if (value == null) {
			return null;
		}
		try {
			return FrameworkUtil.createFilter(value.toString());
		} catch (InvalidSyntaxException e) {
			throw new UnavailableException("The value of " + TARGET + " in the configuration is not a valid filter. So no "
					+ "HTTP runtime is selected, no application can be reached and there is no JakartarsServiceRuntime. "
					+ "Correct it, for example (id=myHttp)");
		}
	}

	/**
	 * The applications have one base path, so they can only be reached where the container has the
	 * same path in front of them. The addresses with the path of the first one are those.
	 */
	private static List<URI> samePath(List<URI> endpoints, boolean report) {
		if (endpoints.isEmpty()) {
			return endpoints;
		}
		String path = ApplicationHandler.normalizeBase(endpoints.get(0).getPath());
		List<URI> result = endpoints.stream().filter(e -> ApplicationHandler.normalizeBase(e.getPath()).equals(path)).toList();
		if (report && result.size() < endpoints.size()) {
			LOG.log(Level.WARNING, "The selected HTTP runtimes have different context paths. The applications can only be reached "
					+ "under one of them, so only the addresses with the path of the first runtime are published in "
					+ "osgi.jakartars.endpoint. Select one runtime with {0}, or give all the same path", TARGET);
		}
		return result;
	}
}
