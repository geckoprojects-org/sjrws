/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.transport;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executor;

import org.eclipse.osgitech.sjrws.spi.Settings;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;

/**
 * Settings of a client. They come from the properties and methods of the
 * {@link jakarta.ws.rs.client.ClientBuilder}.
 *
 * @param connectTimeout how long to wait for a connection, zero for no limit
 * @param readTimeout    how long to wait for data, zero for no limit
 * @param proxy          HTTP proxy or {@code null}
 * @param tls            settings for HTTPS, never {@code null}
 * @param executor       for tasks of the transport, uses virtual threads of the client. Never the executor
 *                       of the application, which can be too small for the transport
 * @param properties     all properties, for settings which only one transport has. Their names start
 *                       with {@code sjrws.client.} and the name of the transport
 */
public record ClientOptions(Duration connectTimeout, Duration readTimeout, InetSocketAddress proxy, TlsOptions tls,
		Executor executor, Map<String, Object> properties) {

	private static final String PREFIX = "sjrws.client.";

	/** Name of the {@link ClientTransport} to use. */
	public static final String TRANSPORT = "sjrws.client.transport";
	/** Milliseconds, a value set with a method of the builder has precedence. */
	public static final String CONNECT_TIMEOUT = "sjrws.client.connect.timeout";
	/** Milliseconds, a value set with a method of the builder has precedence. */
	public static final String READ_TIMEOUT = "sjrws.client.read.timeout";
	/**
	 * Milliseconds from sending a request until its response is read completely, zero for no limit. Not for
	 * event streams. The read timeout only limits each single wait.
	 */
	public static final String TOTAL_TIMEOUT = "sjrws.client.total.timeout";
	/**
	 * Bytes per second which the entity of a response has to deliver at least, zero for no limit. Only the time
	 * the client waits for the server counts, and only after as much of it as the read timeout. Not for event
	 * streams. So a response which still makes progress goes on, and one which only trickles is ended.
	 */
	public static final String MIN_DATA_RATE = "sjrws.client.min.data.rate";
	/**
	 * Bytes, the largest entity of a response which the client collects in memory. Entities which the
	 * application reads as a stream have no limit.
	 */
	public static final String MAX_ENTITY_SIZE = "sjrws.client.max.entity.size";
	/**
	 * Seconds, how long the removal of an extension waits for the requests which use it. Only for clients
	 * which are created by a configuration in OSGi.
	 */
	public static final String SHUTDOWN_TIMEOUT = "sjrws.client.shutdown.timeout";
	/** Host and port of an HTTP proxy, separated by a colon. */
	public static final String PROXY = "sjrws.client.proxy";

	/** Prefix for the settings of {@link TlsOptions}. */
	public static final String TLS = "sjrws.client.tls.";

	/**
	 * Reads the options from properties. Values can be strings.
	 *
	 * @param connectTimeout {@code null} to use the property
	 * @param readTimeout    {@code null} to use the property
	 * @param tls            {@code null} to use the properties
	 */
	public static ClientOptions of(Map<String, Object> properties, Duration connectTimeout, Duration readTimeout, TlsOptions tls,
			Executor executor) {
		Settings settings = new Settings(properties, PREFIX);
		TlsOptions effective = tls == null ? TlsOptions.of(properties, TLS) : tls;
		return new ClientOptions(
				connectTimeout == null ? Duration.ofMillis(settings.number("connect.timeout", 10_000, 0, Integer.MAX_VALUE))
						: connectTimeout,
				readTimeout == null ? Duration.ofMillis(settings.number("read.timeout", 30_000, 0, Integer.MAX_VALUE)) : readTimeout,
				proxy(settings.text("proxy")), effective == null ? TlsOptions.defaults() : effective, executor,
				Map.copyOf(properties));
	}

	private static InetSocketAddress proxy(String value) {
		if (value == null) {
			return null;
		}
		int colon = value.lastIndexOf(':');
		try {
			return InetSocketAddress.createUnresolved(value.substring(0, colon), Integer.parseInt(value.substring(colon + 1)));
		} catch (IndexOutOfBoundsException | IllegalArgumentException e) {
			throw new IllegalArgumentException(PROXY + " is not a host with a port", e);
		}
	}

	/** Without the properties, they can contain passwords. */
	@Override
	public String toString() {
		return "ClientOptions[connectTimeout=" + connectTimeout + ", readTimeout=" + readTimeout + ']';
	}
}
