/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

import javax.net.ssl.SSLContext;

import jakarta.ws.rs.SeBootstrap;

/** Configuration for {@link SeBootstrap}. The host defaults to the loopback interface. */
record BootstrapConfiguration(Map<String, Object> properties) implements SeBootstrap.Configuration {

	@Override
	public Object property(String name) {
		return properties.get(name);
	}

	static final class Builder implements SeBootstrap.Configuration.Builder {

		private final Map<String, Object> properties = new HashMap<>(Map.of(SeBootstrap.Configuration.PROTOCOL, "HTTP",
				SeBootstrap.Configuration.HOST, "localhost", SeBootstrap.Configuration.PORT,
				SeBootstrap.Configuration.DEFAULT_PORT, SeBootstrap.Configuration.ROOT_PATH, "/",
				SeBootstrap.Configuration.SSL_CLIENT_AUTHENTICATION, SeBootstrap.Configuration.SSLClientAuthentication.NONE));

		@Override
		public SeBootstrap.Configuration build() {
			return new BootstrapConfiguration(Map.copyOf(properties));
		}

		@Override
		public SeBootstrap.Configuration.Builder property(String name, Object value) {
			if (value == null) {
				properties.remove(name);
			} else {
				properties.put(name, value);
			}
			return this;
		}

		@Override
		@SuppressWarnings("unchecked")
		public <T> SeBootstrap.Configuration.Builder from(BiFunction<String, Class<T>, Optional<T>> provider) {
			Map<String, Class<?>> known = Map.of(SeBootstrap.Configuration.PROTOCOL, String.class,
					SeBootstrap.Configuration.HOST, String.class, SeBootstrap.Configuration.PORT, Integer.class,
					SeBootstrap.Configuration.ROOT_PATH, String.class, SeBootstrap.Configuration.SSL_CONTEXT,
					SSLContext.class, SeBootstrap.Configuration.SSL_CLIENT_AUTHENTICATION,
					SeBootstrap.Configuration.SSLClientAuthentication.class);
			known.forEach((name, type) -> provider.apply(name, (Class<T>) type).ifPresent(v -> properties.put(name, v)));
			return this;
		}

		@Override
		public SeBootstrap.Configuration.Builder from(Object external) {
			if (external instanceof SeBootstrap.Configuration configuration) {
				from((name, type) -> Optional.ofNullable(configuration.property(name)));
			} else if (external instanceof Map<?, ?> map) {
				map.forEach((name, value) -> property(String.valueOf(name), value));
			}
			return this;
		}
	}
}
