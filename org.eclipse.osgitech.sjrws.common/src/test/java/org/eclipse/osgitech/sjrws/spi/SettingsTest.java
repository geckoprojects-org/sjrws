/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SettingsTest {

	private static Settings settings(Object value) {
		return new Settings(Map.of("test.name", value), "test.");
	}

	@Test
	void missingValuesHaveDefaults() {
		Settings settings = new Settings(Map.of(), "test.");
		assertNull(settings.text("name"));
		assertEquals(5, settings.number("name", 5, 0, 10));
		assertTrue(settings.flag("name", true));
	}

	@Test
	void valuesCanBeStringsOrTyped() {
		assertEquals(7, settings("7").number("name", 5, 0, 10));
		assertEquals(7, settings(7).number("name", 5, 0, 10));
		assertFalse(settings("false").flag("name", true));
		assertFalse(settings(false).flag("name", true));
		assertEquals(List.of("a", "b"), settings("a, b").list("name"));
		assertEquals(List.of("a", "b"), settings(new String[] { "a", "b" }).list("name"));
	}

	@Test
	void invalidValuesAreNotReplacedSilently() {
		assertThrows(IllegalArgumentException.class, () -> settings("11").number("name", 5, 0, 10));
		assertThrows(IllegalArgumentException.class, () -> settings("many").number("name", 5, 0, 10));
		assertThrows(IllegalArgumentException.class, () -> settings("on").flag("name", true));
	}

	@Test
	void insecureProtocolsAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> TlsOptions.of(Map.of("tls.protocols", "TLSv1.1"), "tls."));
		assertNull(TlsOptions.of(Map.of(), "tls."));
	}
}
