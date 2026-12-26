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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;

class HeaderTest {

	@Test
	void lineBreaksCannotAddHeaders() {
		for (String value : new String[] { "a\r\nX-Evil: 1", "a\nb", "a\rb", "a\0b" }) {
			assertThrows(IllegalArgumentException.class, () -> HeaderUtil.checked(value));
		}
		assertEquals("a b", HeaderUtil.checked("a b"));
	}

	@Test
	void separatorsInQuotesDoNotCount() {
		assertEquals(List.of("a=\"1,2\"", "b"), HeaderUtil.split("a=\"1,2\", b", ','));
	}

	@Test
	void acceptIsSortedByQuality() {
		assertEquals(List.of("text/html", "application/json", "*/*"), MediaTypes
				.parseAccept("*/*;q=0.1, application/json;q=0.5, text/html").stream().map(t -> t.getType() + '/' + t.getSubtype()).toList());
	}

	@Test
	void values() {
		assertEquals(MediaType.APPLICATION_JSON_TYPE, MediaType.valueOf("application/json"));
		assertTrue(EntityTag.valueOf("W/\"x\"").isWeak());
		assertEquals(60, CacheControl.valueOf("private, max-age=60").getMaxAge());
		assertEquals("v", NewCookie.valueOf("n=v; Path=/; HttpOnly").getValue());
		assertThrows(IllegalArgumentException.class, () -> MediaType.valueOf("nothing"));
	}

	@Test
	void response() {
		Response response = Response.ok("x").language(Locale.GERMAN).header("X-A", 1).build();
		assertEquals("de", response.getHeaderString("content-language"));
		assertEquals("1", response.getHeaderString("x-a"));
	}
}
