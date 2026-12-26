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

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.spi.Settings;
import org.osgi.framework.BundleContext;

/** Adds servlets to the Servlet Whiteboard, chapter 140. Host, port and TLS are those of its server. */
final class WhiteboardTransport extends ServletTransport {

	private static final Logger LOG = System.getLogger(WhiteboardTransport.class.getName());

	static final String PREFIX = "osgi.http.whiteboard.";

	private final BundleContext context;
	private final List<URI> endpoints;

	WhiteboardTransport(BundleContext context, List<URI> endpoints) {
		this.context = context;
		this.endpoints = endpoints;
	}

	@Override
	public Connector start(RequestHandler handler, ServerOptions options) {
		// the target or the context can be selected in the configuration of the REST whiteboard
		Hashtable<String, Object> properties = new Hashtable<>();
		options.properties().forEach((name, value) -> {
			if (name.startsWith(PREFIX)) {
				properties.put(name, value);
			}
		});
		boolean shared = new Settings(options.properties(), "sjrws.").flag("session.shared", false);
		boolean given = properties.containsKey(PREFIX + "context.select");
		if (shared) {
			LOG.log(Level.INFO, "All applications share their sessions, because sjrws.session.shared is set");
		} else if (given) {
			LOG.log(Level.INFO, "All applications share the sessions of the context which is selected by {0}context.select", PREFIX);
		}
		ServletConnector result = new ServletConnector(context, handler, options, endpoints, properties, shared || given);
		result.setApplications(List.of(""));
		return result;
	}
}
