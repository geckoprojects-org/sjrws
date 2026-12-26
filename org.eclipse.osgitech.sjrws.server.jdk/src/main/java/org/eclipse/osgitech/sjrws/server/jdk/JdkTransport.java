/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.jdk;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import org.osgi.service.component.annotations.Component;

/** Uses the HTTP server of the JDK with a virtual thread for each request. */
@Component
public final class JdkTransport implements ServerTransport {

	private record JdkConnector(HttpServer server, ExecutorService executor, RequestLimiter limiter) implements Connector {

		@Override
		public int port() {
			return server.getAddress().getPort();
		}

		@Override
		public void stop(int graceSeconds) {
			// the server would also wait for requests which were aborted
			limiter.awaitIdle(graceSeconds);
			server.stop(0);
			executor.shutdownNow();
		}
	}

	@Override
	public Connector start(RequestHandler requests, ServerOptions options) throws IOException {
		configure(options);
		InetSocketAddress address = new InetSocketAddress(options.host(), options.port());
		if (address.isUnresolved()) {
			throw new IOException("Unknown host " + options.host());
		}
		HttpServer server;
		if (options.tls() == null) {
			server = HttpServer.create(address, 0);
		} else {
			HttpsServer https = HttpsServer.create(address, 0);
			https.setHttpsConfigurator(new Configurator(options.tls()));
			server = https;
		}
		ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("sjrws-", 0).factory());
		server.setExecutor(executor);
		RequestLimiter limiter = new RequestLimiter(requests, options);
		server.createContext("/", handler(limiter));
		server.start();
		return new JdkConnector(server, executor, limiter);
	}

	private static HttpHandler handler(RequestHandler requests, ServerOptions options) {
		return handler(new RequestLimiter(requests, options));
	}

	private static HttpHandler handler(RequestLimiter limiter) {
		return httpExchange -> {
			JdkExchange exchange = new JdkExchange(httpExchange);
			limiter.handle(exchange);
			exchange.awaitEnd();
		};
	}

	/**
	 * The limits of the JDK server are system properties, which it reads once. Values set by the
	 * administrator have precedence.
	 */
	private static void configure(ServerOptions options) {
		setIfAbsent("sun.net.httpserver.maxReqTime", options.requestTimeout());
		setIfAbsent("sun.net.httpserver.idleInterval", options.idleTimeout());
		setIfAbsent("jdk.httpserver.maxConnections", options.maxConnections());
		setIfAbsent("jdk.http.maxHeaderSize", options.maxHeaderSize());
		setIfAbsent("sun.net.httpserver.maxReqHeaders", 100);
		setIfAbsent("sun.net.httpserver.nodelay", true);
	}

	private static void setIfAbsent(String name, Object value) {
		if (System.getProperty(name) == null) {
			System.setProperty(name, value.toString());
		}
	}

	private static final class Configurator extends HttpsConfigurator {

		private final TlsOptions tls;

		Configurator(TlsOptions tls) {
			super(tls.context());
			this.tls = tls;
		}

		@Override
		public void configure(HttpsParameters parameters) {
			parameters.setSSLParameters(tls.serverParameters());
		}
	}

	@Override
	public <T> T createEndpoint(RequestHandler requests, ServerOptions options, Class<T> type) {
		return type == HttpHandler.class ? type.cast(handler(requests, options)) : null;
	}
}
