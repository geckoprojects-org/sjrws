/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.whiteboard;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.Router;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntimeConstants;

/** The running server with the transport and the settings it was started with. */
final class Server {

	private static final Logger LOG = System.getLogger(Server.class.getName());

	private static final int MAX_ATTEMPTS = 5;

	private final ServerTransport transport;
	private final Settings settings;
	private final Router router;
	private final ServerTransport.Connector connector;

	private Server(ServerTransport transport, Settings settings, Router router, ServerTransport.Connector connector) {
		this.transport = transport;
		this.settings = settings;
		this.router = router;
		this.connector = connector;
	}

	static Server start(ServerTransport transport, Settings settings) throws IOException {
		ServerOptions options = transport.adapt(settings.options());
		Router router = new Router(options);
		Server result = new Server(transport, settings, router, connect(transport, options, router));
		String[] endpoints = result.endpoints();
		LOG.log(Level.INFO, "The whiteboard is available at {0}",
				endpoints.length == 0 ? "the web server it is registered with, which has not published an address" : String.join(", ", endpoints));
		if (result.isLocal()) {
			LOG.log(Level.INFO, "It can only be reached from this computer or container. For access from the network, set {0}=0.0.0.0",
					ServerOptions.HOST);
		}
		return result;
	}

	/** Whether our own server only listens on the loopback interface. */
	private boolean isLocal() {
		try {
			return connector.endpoints().isEmpty() && connector.port() >= 0 && InetAddress.getByName(settings.options().host()).isLoopbackAddress();
		} catch (UnknownHostException e) {
			return false;
		}
	}

	/** After a server was stopped, the operating system needs up to some milliseconds to release the port. */
	private static ServerTransport.Connector connect(ServerTransport transport, ServerOptions options, Router router)
			throws IOException {
		for (int attempt = 1;; attempt++) {
			try {
				return transport.start(router, options);
			} catch (IOException e) {
				if (attempt == MAX_ATTEMPTS || options.port() == 0) {
					throw e;
				}
				LOG.log(Level.DEBUG, "The server is started again", e);
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
			}
		}
	}

	/** Whether it can go on with other settings, see {@link #with}. */
	boolean canUse(ServerTransport wantedTransport, Settings wantedSettings) {
		return uses(wantedTransport) && settings.sameServer(wantedSettings);
	}

	boolean hasRuntimeProperties(Settings wantedSettings) {
		return settings.sameRuntimeProperties(wantedSettings);
	}

	/** The same server with other properties for the runtime service. No connection is touched. */
	Server with(Settings other) {
		return new Server(transport, new Settings(other.runtimeProperties(), settings.options(), settings.context()), router,
				connector);
	}

	boolean uses(ServerTransport other) {
		return transport == other;
	}

	/** Whether the server it was added to has other addresses now, so that it has to be started again. */
	boolean isStale() {
		return connector.isStale();
	}

	/** The path in front of the paths of all applications. */
	String context() {
		List<URI> given = connector.endpoints();
		String outer = given.isEmpty() ? "" : ApplicationHandler.normalizeBase(given.get(0).getPath());
		return outer + settings.context();
	}

	void setApplications(Collection<ApplicationHandler> applications) {
		router.setApplications(applications);
		connector.setApplications(applications.stream().map(ApplicationHandler::basePath).toList());
	}

	void stop() {
		router.setApplications(List.of());
		connector.stop(settings.options().shutdownTimeout());
	}

	Map<String, Object> runtimeProperties() {
		Map<String, Object> result = new HashMap<>(settings.runtimeProperties());
		result.put(JakartarsServiceRuntimeConstants.JAKARTA_RS_SERVICE_ENDPOINT, endpoints());
		return result;
	}

	private String[] endpoints() {
		List<URI> given = connector.endpoints();
		if (!given.isEmpty()) {
			return given.stream().map(u -> u.resolve(context() + "/").toString()).toArray(String[]::new);
		}
		if (connector.port() < 0) {
			// registered with a web server of others, which has no address to publish
			return new String[0];
		}
		ServerOptions options = settings.options();
		String end = ":" + connector.port() + settings.context() + "/";
		String scheme = options.tls() == null ? "http://" : "https://";
		return hosts(options.host()).stream().map(h -> scheme + h + end).toArray(String[]::new);
	}

	/** The names under which the server can be reached, all addresses if it listens on every interface. */
	private static Set<String> hosts(String host) {
		if (!host.equals("0.0.0.0") && !host.equals("::") && !host.equals("[::]")) {
			return Set.of(host.indexOf(':') >= 0 && !host.startsWith("[") ? "[" + host + "]" : host);
		}
		Set<String> result = new LinkedHashSet<>();
		result.add("localhost");
		try {
			NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses)
					.filter(a -> !a.isLoopbackAddress() && !a.isLinkLocalAddress()).map(Server::text).forEach(result::add);
		} catch (SocketException e) {
			LOG.log(Level.DEBUG, "The network interfaces cannot be read", e);
		}
		return result;
	}

	private static String text(InetAddress address) {
		String text = address.getHostAddress();
		return address instanceof Inet6Address ? "[" + text.replaceFirst("%.*", "") + "]" : text;
	}
}
