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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import org.eclipse.osgitech.sjrws.osgi.ConfigurationListener;
import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;

/**
 * The configuration of the whiteboard.
 *
 * @param runtimeProperties properties for the runtime service, so that services can select a whiteboard
 * @param options           settings of the server
 * @param context           encoded path in front of the paths of all applications, "" for the root
 */
record Settings(Map<String, Object> runtimeProperties, ServerOptions options, String context) {

	/** Path in front of the paths of all applications. */
	static final String CONTEXT_PATH = "sjrws.context.path";

	/** Can also be framework properties, a bundle cannot ask for all of them. */
	private static final List<String> NAMES = List.of(ServerOptions.HOST, ServerOptions.PORT, ServerOptions.MAX_ENTITY_SIZE,
			ServerOptions.MAX_HEADER_SIZE, ServerOptions.MAX_REQUESTS, ServerOptions.MAX_CONNECTIONS,
			ServerOptions.REQUEST_TIMEOUT, ServerOptions.IDLE_TIMEOUT, ServerOptions.SHUTDOWN_TIMEOUT,
			ServerOptions.ALLOWED_HOSTS, ServerOptions.SECURITY_HEADERS, CONTEXT_PATH,
			ServerOptions.TLS + TlsOptions.KEYSTORE, ServerOptions.TLS + TlsOptions.KEYSTORE_TYPE,
			ServerOptions.TLS + TlsOptions.KEYSTORE_PASSWORD, ServerOptions.TLS + TlsOptions.KEYSTORE_PASSWORD_FILE,
			ServerOptions.TLS + TlsOptions.TRUSTSTORE, ServerOptions.TLS + TlsOptions.TRUSTSTORE_TYPE,
			ServerOptions.TLS + TlsOptions.TRUSTSTORE_PASSWORD, ServerOptions.TLS + TlsOptions.TRUSTSTORE_PASSWORD_FILE,
			ServerOptions.TLS + TlsOptions.PROTOCOLS, ServerOptions.TLS + TlsOptions.CIPHER_SUITES,
			ServerOptions.TLS + TlsOptions.CLIENT_AUTHENTICATION);

	/**
	 * @param configuration from the Configuration Admin Service
	 * @param framework     returns framework properties, they are used if the configuration has no value
	 * @throws IllegalArgumentException if a value is not valid
	 */
	static Settings of(Map<String, Object> configuration, UnaryOperator<String> framework) {
		Map<String, Object> all = new HashMap<>(configuration);
		for (String name : NAMES) {
			String value = framework.apply(name);
			if (value != null) {
				all.putIfAbsent(name, value);
			}
		}
		Object context = all.get(CONTEXT_PATH);
		return new Settings(ConfigurationListener.publicProperties(all), ServerOptions.of(all),
				context == null ? "" : ApplicationHandler.normalizeBase(context.toString()));
	}
}
