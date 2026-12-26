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
import java.util.Hashtable;
import java.util.List;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import jakarta.servlet.Servlet;

/** Adds a servlet to the Servlet Whiteboard, chapter 140. Host, port and TLS are those of its server. */
final class WhiteboardTransport extends ServletTransport {

	private static final String PREFIX = "osgi.http.whiteboard.";

	private record WhiteboardConnector(ServiceRegistration<Servlet> registration, RestServlet servlet, List<URI> endpoints)
			implements Connector {

		@Override
		public int port() {
			return endpoints.isEmpty() ? -1 : endpoints.get(0).getPort();
		}

		@Override
		public void stop(int graceSeconds) {
			try {
				registration.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
			}
			servlet.awaitIdle(graceSeconds);
		}
	}

	private final BundleContext context;
	private final List<URI> endpoints;

	WhiteboardTransport(BundleContext context, List<URI> endpoints) {
		this.context = context;
		this.endpoints = endpoints;
	}

	@Override
	public Connector start(RequestHandler handler, ServerOptions options) {
		Hashtable<String, Object> properties = new Hashtable<>();
		properties.put(PREFIX + "servlet.pattern", "/*");
		properties.put(PREFIX + "servlet.name", "sjrws");
		properties.put(PREFIX + "servlet.asyncSupported", true);
		// the context or the server can be selected in the configuration of the REST whiteboard
		options.properties().forEach((name, value) -> {
			if (name.startsWith(PREFIX)) {
				properties.put(name, value);
			}
		});
		RestServlet servlet = new RestServlet(handler, options, true);
		return new WhiteboardConnector(context.registerService(Servlet.class, servlet, properties), servlet, endpoints);
	}
}
