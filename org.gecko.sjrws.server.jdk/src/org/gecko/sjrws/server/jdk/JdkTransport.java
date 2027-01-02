/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.jdk;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.server.transport.RequestHandler;
import org.gecko.sjrws.server.transport.RequestLimiter;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.gecko.sjrws.server.transport.Watchdog;
import org.gecko.sjrws.spi.TlsOptions;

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

	private static final String MAX_REQUEST_TIME = "sun.net.httpserver.maxReqTime";

	private static final String MAX_HEADERS = "sun.net.httpserver.maxReqHeaders";

	/** The number of headers which the server of the JDK accepts by itself. */
	private static final int DEFAULT_MAX_HEADERS = 200;

	/** Slightly more than the default, so that the effect tells whether the system properties were read. */
	private static final int MARKER = DEFAULT_MAX_HEADERS + 10;

	private static final List<String> LIMITS = List.of(MAX_REQUEST_TIME, MAX_HEADERS, "sun.net.httpserver.idleInterval",
			"jdk.httpserver.maxConnections", "sun.net.httpserver.maxIdleConnections", "sun.net.httpserver.maxReqHeaderSize");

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
		boolean ownBodyTimeout = configure(options);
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
		server.createContext("/", handler(limiter, watchdog, options, ownBodyTimeout));
		server.start();
		return new JdkConnector(server, executor, limiter, watchdog);
	}

	/**
	 * @param watchdog       {@code null} for a server of somebody else, who is responsible for clients which do not read
	 * @param ownBodyTimeout whether the server of the JDK does not apply the timeout for the request
	 */
	private static HttpHandler handler(RequestLimiter limiter, Watchdog watchdog, ServerOptions options, boolean ownBodyTimeout) {
		long timeout = TimeUnit.SECONDS.toNanos(options.requestTimeout());
		return httpExchange -> {
			JdkExchange exchange = new JdkExchange(httpExchange, watchdog, timeout, ownBodyTimeout);
			limiter.handle(exchange);
			exchange.awaitEnd();
		};
	}

	/**
	 * The limits of the JDK server are system properties, which it reads once for the whole virtual
	 * machine. So only the first server can set them, and values set by the administrator have
	 * precedence. They are not removed with the server: they tell the next one which limits are in force.
	 * If somebody else had a server before, for example an agent for metrics, they come too late.
	 *
	 * @return whether the server of the JDK does not apply the configured timeout for a request
	 */
	private static synchronized boolean configure(ServerOptions options) {
		StringJoiner ignored = new StringJoiner(", ");
		Map<String, String> before = new HashMap<>();
		for (String property : LIMITS) {
			before.put(property, System.getProperty(property));
		}
		apply(MAX_REQUEST_TIME, ServerOptions.REQUEST_TIMEOUT, options.requestTimeout(), ignored);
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
		boolean marked = before.get(MAX_HEADERS) == null;
		if (marked) {
			System.setProperty(MAX_HEADERS, Integer.toString(MARKER));
		}
		if (marked && !limitsAreInForce()) {
			// otherwise the next server would believe them
			before.forEach((property, value) -> {
				if (value == null) {
					System.clearProperty(property);
				}
			});
			LOG.log(Level.WARNING,
					"The limits of the HTTP server of the JDK have no effect, because something else in this Java virtual machine has"
							+ " used that server before, for example a Java agent for metrics. {0}, {1} and {2} do not apply, and {3}"
							+ " applies to the body of a request but not to its headers. Clients can keep any number of connections open."
							+ " Set the system properties {4}={5}, {6}={7}, {8}={9} and {10}={11} when the virtual machine is started, or"
							+ " use the Jetty or Netty transport, which have limits for each server.",
					ServerOptions.MAX_CONNECTIONS, ServerOptions.MAX_HEADER_SIZE, ServerOptions.IDLE_TIMEOUT, ServerOptions.REQUEST_TIMEOUT,
					MAX_REQUEST_TIME, text(options.requestTimeout()), "sun.net.httpserver.idleInterval", text(options.idleTimeout()),
					"jdk.httpserver.maxConnections", text(options.maxConnections()), "sun.net.httpserver.maxReqHeaderSize",
					text(options.maxHeaderSize()));
			return true;
		}
		if (ignored.length() > 0) {
			LOG.log(Level.WARNING,
					"The HTTP server of the JDK has one set of limits for the whole Java virtual machine, which is fixed with"
							+ " its first server or by system properties. This server therefore runs with other limits than"
							+ " configured: {0}. Set these system properties when the virtual machine is started, or use the"
							+ " Jetty or Netty transport, which have limits for each server.",
					ignored);
		}
		return !text(options.requestTimeout()).equals(System.getProperty(MAX_REQUEST_TIME).strip());
	}

	/** Without the separators which a message would add to a number. */
	private static String text(int value) {
		return Integer.toString(value);
	}

	/**
	 * Whether the server of the JDK has read the system properties after they were set. It does not tell, so a server
	 * which only exists for this moment gets more headers than it accepts by default.
	 */
	private static boolean limitsAreInForce() {
		try {
			InetAddress loopback = InetAddress.getLoopbackAddress();
			HttpServer server = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
			try {
				server.createContext("/", exchange -> {
					exchange.sendResponseHeaders(204, -1);
					exchange.close();
				});
				server.start();
				StringBuilder request = new StringBuilder("GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n");
				for (int i = 0; i < DEFAULT_MAX_HEADERS; i++) {
					request.append('h').append(i).append(": 1\r\n");
				}
				try (Socket socket = new Socket()) {
					socket.connect(server.getAddress(), 5000);
					socket.setSoTimeout(5000);
					socket.getOutputStream().write(request.append("\r\n").toString().getBytes(StandardCharsets.US_ASCII));
					return new String(socket.getInputStream().readNBytes(12), StandardCharsets.US_ASCII).equals("HTTP/1.1 204");
				}
			} finally {
				server.stop(0);
			}
		} catch (IOException e) {
			// the connection is closed without an answer if there are too many headers
			LOG.log(Level.DEBUG, "The server of the JDK did not accept more headers than by default", e);
			return false;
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
		return type == HttpHandler.class ? type.cast(handler(new RequestLimiter(requests, options), null, options, false)) : null;
	}
}
