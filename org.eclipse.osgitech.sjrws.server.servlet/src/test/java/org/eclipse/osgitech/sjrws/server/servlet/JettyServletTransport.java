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

import javax.net.ssl.SSLEngine;

import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

/** Starts a servlet container for the tests. */
public class JettyServletTransport extends ServletTransport {

	@Override
	public Connector start(RequestHandler handler, ServerOptions options) throws IOException {
		Server server = new Server();
		HttpConfiguration configuration = new HttpConfiguration();
		configuration.setSendServerVersion(false);
		// the tests check the reaction of our code to strange paths
		configuration.setUriCompliance(UriCompliance.UNSAFE);
		// limits and timeouts are a matter of the container, the tests expect those of the options
		configuration.setRequestHeaderSize(options.maxHeaderSize());
		ServerConnector connector;
		if (options.tls() == null) {
			connector = new ServerConnector(server, new HttpConnectionFactory(configuration));
		} else {
			// what an administrator of the container would configure
			configuration.addCustomizer(new SecureRequestCustomizer(false));
			SslContextFactory.Server tls = new SslContextFactory.Server() {

				@Override
				public void customize(SSLEngine engine) {
					engine.setSSLParameters(options.tls().serverParameters());
				}
			};
			tls.setSslContext(options.tls().context());
			HttpConnectionFactory http = new HttpConnectionFactory(configuration);
			connector = new ServerConnector(server, new SslConnectionFactory(tls, http.getProtocol()), http);
		}
		connector.setHost(options.host());
		connector.setPort(options.port());
		connector.setIdleTimeout(options.idleTimeout() * 1000L);
		server.addConnector(connector);
		ServletContextHandler context = new ServletContextHandler("/", ServletContextHandler.SESSIONS);
		context.getServletHandler().setDecodeAmbiguousURIs(true);
		RestServlet servlet = createEndpoint(handler, options, RestServlet.class);
		ServletHolder holder = new ServletHolder(servlet);
		holder.setAsyncSupported(true);
		context.addServlet(holder, "/*");
		server.setHandler(context);
		try {
			server.start();
		} catch (Exception e) {
			throw new IOException(e);
		}
		return new Connector() {

			@Override
			public int port() {
				return connector.getLocalPort();
			}

			@Override
			public void stop(int graceSeconds) {
				servlet.awaitIdle(graceSeconds);
				try {
					server.stop();
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			}
		};
	}
}
