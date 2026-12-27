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

import java.io.IOException;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;

import jakarta.servlet.Servlet;

/** Creates servlets for a container. It cannot start one, in OSGi {@link WhiteboardTransport} adds the servlet to it. */
public class ServletTransport implements ServerTransport {

	@Override
	public Connector start(RequestHandler handler, ServerOptions options) throws IOException {
		throw new IOException("A servlet container has to be started by its own means");
	}

	@Override
	public ServerOptions adapt(ServerOptions options) {
		return options.withoutHostDefaults();
	}

	@Override
	public <T> T createEndpoint(RequestHandler handler, ServerOptions options, Class<T> type) {
		return type.isAssignableFrom(RestServlet.class) && Servlet.class.isAssignableFrom(type)
				? type.cast(new RestServlet(new RequestLimiter(handler, options), null))
				: null;
	}
}
