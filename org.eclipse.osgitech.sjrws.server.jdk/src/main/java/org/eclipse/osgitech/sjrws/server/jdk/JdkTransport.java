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
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.InetSocketAddress;
import java.util.StringJoiner;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.server.transport.Watchdog;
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

	private static final Logger LOG = System.getLogger(JdkTransport.class.getName());

	private record JdkConnector(HttpServer server, ExecutorService executor, RequestLimiter limiter, Watchdog watchdog)
			implements Connector {

		@Override
		public int port() {
			return server.getAddress().getPort();
		}

		@Override
		public void stop(int graceSeconds) {
			// The server cannot close its port and keep the connections. It would also wait for requests
			// which were aborted. So the limiter rejects new requests while it waits for the running ones.
			limiter.awaitIdle(graceSeconds);
			server.stop(0);
			executor.shutdownNow();
			watchdog.close();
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
		Watchdog watchdog = new Watchdog(options.requestTimeout());
		server.createContext("/", handler(limiter, watchdog, options));
		server.start();
		return new JdkConnector(server, executor, limiter, watchdog);
	}

	/** @param watchdog {@code null} for a server of somebody else, who is responsible for clients which do not read */
	private static HttpHandler handler(RequestLimiter limiter, Watchdog watchdog, ServerOptions options) {
		long writeTimeout = TimeUnit.SECONDS.toNanos(options.requestTimeout());
		return httpExchange -> {
			JdkExchange exchange = new JdkExchange(httpExchange, watchdog, writeTimeout);
			limiter.handle(exchange);
			exchange.awaitEnd();
		};
	}

	/**
	 * The limits of the JDK server are system properties, which it reads once for the whole virtual
	 * machine. So only the first server can set them, and values set by the administrator have
	 * precedence. They are not removed with the server: they tell the next one which limits are in force.
	 */
	private static synchronized void configure(ServerOptions options) {
		StringJoiner ignored = new StringJoiner(", ");
		apply("sun.net.httpserver.maxReqTime", ServerOptions.REQUEST_TIMEOUT, options.requestTimeout(), ignored);
		apply("sun.net.httpserver.idleInterval", ServerOptions.IDLE_TIMEOUT, options.idleTimeout(), ignored);
		apply("jdk.httpserver.maxConnections", ServerOptions.MAX_CONNECTIONS, options.maxConnections(), ignored);
		// 200 without this: the server then closes every further connection after its response without telling
		// the client, whose next request on it fails
		apply("sun.net.httpserver.maxIdleConnections", ServerOptions.MAX_CONNECTIONS, options.maxConnections(), ignored);
		// not jdk.http.maxHeaderSize, that one is for the responses which clients of the JDK receive
		apply("sun.net.httpserver.maxReqHeaderSize", ServerOptions.MAX_HEADER_SIZE, options.maxHeaderSize(), ignored);
		if (System.getProperty("sun.net.httpserver.nodelay") == null) {
			System.setProperty("sun.net.httpserver.nodelay", "true");
		}
		if (ignored.length() > 0) {
			LOG.log(Level.WARNING,
					"The HTTP server of the JDK has one set of limits for the whole Java virtual machine, which is fixed with"
							+ " its first server or by system properties. This server therefore runs with other limits than"
							+ " configured: {0}. Set these system properties when the virtual machine is started, or use the"
							+ " Jetty or Netty transport, which have limits for each server.",
					ignored);
		}
	}

	private static void apply(String property, String option, int value, StringJoiner ignored) {
		String effective = System.getProperty(property);
		if (effective == null) {
			System.setProperty(property, Integer.toString(value));
		} else if (!effective.strip().equals(Integer.toString(value))) {
			ignored.add(option + "=" + value + " but " + property + "=" + (effective.matches("-?\\d{1,10}") ? effective : "?"));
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
		return type == HttpHandler.class ? type.cast(handler(new RequestLimiter(requests, options), null, options)) : null;
	}
}
