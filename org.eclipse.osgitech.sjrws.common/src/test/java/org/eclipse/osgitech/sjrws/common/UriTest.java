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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.util.Map;

import org.junit.jupiter.api.Test;

import jakarta.ws.rs.core.UriBuilder;

class UriTest {

	@Test
	void valuesAreEncoded() {
		assertEquals("http://host/a%2Fb/c%20d?q=1%262",
				UriBuilder.fromUri("http://host").path("{x}/{y}").queryParam("q", "{q}").build("a/b", "c d", "1&2").toString());
	}

	@Test
	void missingValues() {
		assertThrows(IllegalArgumentException.class, () -> UriBuilder.fromPath("{x}").build());
	}

	@Test
	void templatesWithExpressions() {
		assertEquals("/7/x", UriBuilder.fromPath("/{id: [0-9]{1,3}}/x").buildFromMap(Map.of("id", 7)).toString());
	}

	@Test
	void ambiguousPathsAreRejected() {
		for (String path : new String[] { "/a/%2e%2e/b", "/a%2f..%2fb", "/a%5cb", "/a%00", "/%zz", "/a;x/../b" }) {
			String normalized;
			try {
				normalized = UriUtil.normalizePath(path);
			} catch (IllegalArgumentException e) {
				continue;
			}
			// what remains must not contain a way out any more
			assertEquals(URI.create(normalized).normalize().toString(), normalized, path);
		}
	}

	@Test
	void privateCharactersAreNoTemplates() {
		assertEquals("http://h/VALUE/%EE%80%80/z", UriBuilder.fromUri("http://h/{a}/\uE000/z").build("VALUE").toString());
		assertEquals("http://h/%EE%80%81/1/2", UriBuilder.fromUri("http://h/\uE001/{a}/{b}").build(1, 2).toString());
		assertEquals("/%EF%BF%BD/1", UriBuilder.fromPath("/\uFFFD").path("{a}").build(1).toString());
		assertThrows(IllegalArgumentException.class, () -> UriBuilder.fromPath("{a}").scheme("1x"));
	}
}
