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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class ServerOptionsTest {

	@Test
	void defaultsAreSecure() {
		ServerOptions options = ServerOptions.of(Map.of());
		assertEquals("localhost", options.host());
		assertTrue(options.allowedHosts().contains("localhost"));
		assertEquals(1024 * 1024, options.maxEntitySize());
		assertTrue(options.securityHeaders());
		assertNull(options.tls());
	}

	@Test
	void allowedHosts() {
		assertEquals(Set.of(), ServerOptions.of(Map.of(ServerOptions.HOST, "0.0.0.0")).allowedHosts());
		assertEquals(Set.of("api.example.com"),
				ServerOptions.of(Map.of(ServerOptions.ALLOWED_HOSTS, "API.example.com")).allowedHosts());
		assertEquals(Set.of(), ServerOptions.of(Map.of()).withoutHostDefaults().allowedHosts());
		assertEquals(Set.of("a"), ServerOptions.of(Map.of(ServerOptions.ALLOWED_HOSTS, "a")).withoutHostDefaults().allowedHosts());
	}

	@Test
	void invalidValues() {
		assertThrows(IllegalArgumentException.class, () -> ServerOptions.of(Map.of(ServerOptions.PORT, 70000)));
		assertThrows(IllegalArgumentException.class, () -> ServerOptions.of(Map.of(ServerOptions.TLS + "protocols", "TLSv1.3")));
	}

	@Test
	void passwordsAreNotPrinted() {
		assertFalse(ServerOptions.of(Map.of("sjrws.other.password", "secret")).toString().contains("secret"));
	}
}
