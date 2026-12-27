/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.transport;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.osgitech.sjrws.spi.Settings;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;

/**
 * Settings of a server. The defaults are the safe choice.
 *
 * @param host            interface to listen on, the loopback interface by default
 * @param port            port to listen on, 0 for any free one
 * @param maxEntitySize   largest accepted request entity in bytes, applied by the {@link RequestHandler}
 * @param maxHeaderSize   largest accepted size of all request headers in bytes
 * @param maxRequests     number of requests which are processed at the same time, others wait up to a second and then get the status 503
 * @param maxSuspended    number of requests which wait for their response without a thread, and of event
 *                        streams. Further ones get the status 503. Applied by the {@link RequestHandler}
 * @param suspendTimeout  seconds after which a suspended request without a timeout of its own gets the
 *                        status 503, 0 for no limit. Applied by the {@link RequestHandler}
 * @param maxConnections  number of open connections
 * @param requestTimeout  seconds a client has to send a request
 * @param idleTimeout     seconds after which an unused connection is closed
 * @param shutdownTimeout seconds running requests may take to complete when the server is stopped
 * @param allowedHosts    accepted names in the Host header, empty for any name. Applied by the {@link RequestHandler}
 * @param securityHeaders whether to add security headers which the application did not set
 * @param tls             settings for HTTPS, {@code null} for plain HTTP
 * @param properties      all properties, for settings which only one transport has. Their names start
 *                        with {@code sjrws.} and the name of the transport
 */
public record ServerOptions(String host, int port, long maxEntitySize, int maxHeaderSize, int maxRequests, int maxSuspended,
		int suspendTimeout, int maxConnections, int requestTimeout, int idleTimeout, int shutdownTimeout, Set<String> allowedHosts, boolean securityHeaders,
		TlsOptions tls, Map<String, Object> properties) {

	private static final String PREFIX = "sjrws.";
	public static final String HOST = "sjrws.host";
	public static final String PORT = "sjrws.port";
	public static final String MAX_ENTITY_SIZE = "sjrws.max.entity.size";
	public static final String MAX_HEADER_SIZE = "sjrws.max.header.size";
	public static final String MAX_REQUESTS = "sjrws.max.requests";
	public static final String MAX_SUSPENDED = "sjrws.max.suspended";
	public static final String SUSPEND_TIMEOUT = "sjrws.suspend.timeout";
	public static final String MAX_CONNECTIONS = "sjrws.max.connections";
	public static final String REQUEST_TIMEOUT = "sjrws.request.timeout";
	public static final String IDLE_TIMEOUT = "sjrws.idle.timeout";
	public static final String SHUTDOWN_TIMEOUT = "sjrws.shutdown.timeout";
	public static final String ALLOWED_HOSTS = "sjrws.allowed.hosts";
	public static final String SECURITY_HEADERS = "sjrws.security.headers";

	/** Prefix for the settings of {@link TlsOptions}. */
	public static final String TLS = "sjrws.tls.";

	/** Names which can only be used on the machine itself. */
	private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

	/** Reads the options from a map. Values can be strings. */
	public static ServerOptions of(Map<String, ?> properties) {
		TlsOptions tls = TlsOptions.of(properties, TLS);
		if (tls != null && properties.get(TLS + TlsOptions.KEYSTORE) == null) {
			throw new IllegalArgumentException("A server needs a key store: " + TLS + TlsOptions.KEYSTORE);
		}
		return of(properties, tls);
	}

	/** Reads the options from a map, but uses the given TLS settings. */
	public static ServerOptions of(Map<String, ?> properties, TlsOptions tls) {
		Settings settings = new Settings(properties, PREFIX);
		String host = settings.text(name(HOST), "localhost");
		List<String> allowed = settings.list(name(ALLOWED_HOSTS));
		// the default protects services on the loopback interface from DNS rebinding
		Set<String> hosts = allowed == null ? isLoopback(host) ? loopbackNames(host) : Set.of()
				: allowed.contains("*") ? Set.of()
						: allowed.stream().map(h -> h.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
		return new ServerOptions(host, (int) settings.number(name(PORT), 8080, 0, 65535),
				settings.number(name(MAX_ENTITY_SIZE), 1024 * 1024, 0, Long.MAX_VALUE),
				(int) settings.number(name(MAX_HEADER_SIZE), 32 * 1024, 1024, 1024 * 1024),
				(int) settings.number(name(MAX_REQUESTS), 64, 1, Integer.MAX_VALUE),
				(int) settings.number(name(MAX_SUSPENDED), 64, 0, Integer.MAX_VALUE),
				(int) settings.number(name(SUSPEND_TIMEOUT), 60, 0, 86400),
				(int) settings.number(name(MAX_CONNECTIONS), 256, 1, Integer.MAX_VALUE),
				(int) settings.number(name(REQUEST_TIMEOUT), 30, 1, 86400),
				(int) settings.number(name(IDLE_TIMEOUT), 30, 1, 86400),
				(int) settings.number(name(SHUTDOWN_TIMEOUT), 5, 0, 3600), hosts,
				settings.flag(name(SECURITY_HEADERS), true), tls, withoutPasswords(properties));
	}

	/**
	 * Whether the address can only be reached from this machine. Decided by the address and not by its
	 * spelling: 127.0.0.2, 0:0:0:0:0:0:0:1 and Localhost are loopback addresses as well.
	 */
	private static boolean isLoopback(String host) {
		if (LOOPBACK.contains(host.toLowerCase(Locale.ROOT))) {
			return true;
		}
		try {
			// a name is resolved here as the server does it when it starts
			return InetAddress.getByName(host).isLoopbackAddress();
		} catch (UnknownHostException e) {
			// the server will not start
			return false;
		}
	}

	/** The usual names, and the configured one as clients on this machine may use it. */
	private static Set<String> loopbackNames(String host) {
		String name = host.toLowerCase(Locale.ROOT);
		if (LOOPBACK.contains(name)) {
			return LOOPBACK;
		}
		Set<String> names = new HashSet<>(LOOPBACK);
		names.add(name);
		if (name.indexOf(':') >= 0 && !name.startsWith("[")) {
			names.add('[' + name + ']');
		}
		return Set.copyOf(names);
	}

	/** The passwords of the stores are not needed any more and must not stay in memory with the server. */
	private static Map<String, Object> withoutPasswords(Map<String, ?> properties) {
		Map<String, Object> result = new HashMap<>(properties);
		result.keySet().removeIf(name -> name.startsWith(TLS) && name.endsWith(".password"));
		return Map.copyOf(result);
	}

	/**
	 * Options for a container which was started by others. The {@link #host()} says nothing about its
	 * addresses, so only host names which are configured explicitly are checked.
	 */
	public ServerOptions withoutHostDefaults() {
		return properties.containsKey(ALLOWED_HOSTS) ? this
				: new ServerOptions(host, port, maxEntitySize, maxHeaderSize, maxRequests, maxSuspended, suspendTimeout,
						maxConnections, requestTimeout,
						idleTimeout, shutdownTimeout, Set.of(), securityHeaders, tls, properties);
	}

	private static String name(String property) {
		return property.substring(PREFIX.length());
	}

	/** Without the properties, they can contain passwords. */
	@Override
	public String toString() {
		return (tls == null ? "http://" : "https://") + host + ':' + port;
	}
}
