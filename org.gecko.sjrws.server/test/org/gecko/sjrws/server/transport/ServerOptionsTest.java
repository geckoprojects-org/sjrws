/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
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

	/** The protection from DNS rebinding depends on the address, not on how it is written. */
	@Test
	void everyLoopbackAddressRestrictsTheHostHeader() {
		for (String host : new String[] { "localhost", "Localhost", "127.0.0.1", "127.0.0.2", "::1", "0:0:0:0:0:0:0:1" }) {
			Set<String> allowed = ServerOptions.of(Map.of(ServerOptions.HOST, host)).allowedHosts();
			assertTrue(allowed.contains("localhost") && allowed.contains("127.0.0.1") && allowed.contains("[::1]"), host);
			assertFalse(allowed.contains("attacker.example.com"), host);
		}
		assertTrue(ServerOptions.of(Map.of(ServerOptions.HOST, "127.0.0.2")).allowedHosts().contains("127.0.0.2"));
		assertTrue(ServerOptions.of(Map.of(ServerOptions.HOST, "0:0:0:0:0:0:0:1")).allowedHosts().contains("[0:0:0:0:0:0:0:1]"));
		assertEquals(Set.of(), ServerOptions.of(Map.of(ServerOptions.HOST, "::")).allowedHosts());
		assertEquals(Set.of(), ServerOptions.of(Map.of(ServerOptions.HOST, "192.0.2.1")).allowedHosts());
	}

	@Test
	void passwordsOfTheStoresAreNotKept() {
		Map<String, Object> kept = ServerOptions.of(Map.of(ServerOptions.TLS + "keystore.password", "secret",
				ServerOptions.TLS + "truststore.password", "secret", "sjrws.other", "x"), null).properties();
		assertEquals(Map.of("sjrws.other", "x"), kept);
	}

	@Test
	void invalidValues() {
		assertThrows(IllegalArgumentException.class, () -> ServerOptions.of(Map.of(ServerOptions.PORT, 70000)));
		assertThrows(IllegalArgumentException.class, () -> ServerOptions.of(Map.of(ServerOptions.TLS + "protocols", "TLSv1.3")));
	}

	@Test
	void emptyKeyStoreIsNoKeyStore() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ServerOptions.of(
				Map.of(ServerOptions.TLS + "protocols", "TLSv1.3", ServerOptions.TLS + "keystore", " ")));
		assertTrue(e.getMessage().startsWith("A server needs a key store"), e.getMessage());
	}

	@Test
	void passwordsAreNotPrinted() {
		assertFalse(ServerOptions.of(Map.of("sjrws.other.password", "secret")).toString().contains("secret"));
	}

	/**
	 * A list without a name is no permission for every name: the protection from DNS rebinding stays, as the
	 * documentation says ("An empty value counts as a missing one").
	 */
	@Test
	void emptyListOfAllowedHostsKeepsTheNamesOfTheLoopbackInterface() {
		Set<String> defaults = ServerOptions.of(Map.of()).allowedHosts();
		assertTrue(defaults.contains("localhost") && !defaults.contains("evil.example"));
		assertEquals(defaults, ServerOptions.of(Map.of(ServerOptions.ALLOWED_HOSTS, "")).allowedHosts(), "empty string");
		assertEquals(defaults, ServerOptions.of(Map.of(ServerOptions.ALLOWED_HOSTS, " , ")).allowedHosts(), "only separators");
		assertEquals(defaults, ServerOptions.of(Map.of(ServerOptions.ALLOWED_HOSTS, new String[0])).allowedHosts(), "empty array");
		assertEquals(defaults, ServerOptions.of(Map.of(ServerOptions.ALLOWED_HOSTS, List.of())).allowedHosts(), "empty collection");
	}
}
