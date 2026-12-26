/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import java.util.List;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedMap;

/** Response headers recommended by the OWASP REST Security Cheat Sheet. */
final class SecurityHeaders {

	private SecurityHeaders() {
	}

	/** Adds the headers which are not set yet. */
	static void add(MultivaluedMap<String, String> headers, boolean secure) {
		putIfAbsent(headers, "X-Content-Type-Options", "nosniff");
		putIfAbsent(headers, "Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'");
		putIfAbsent(headers, "Referrer-Policy", "no-referrer");
		if (!headers.containsKey(HttpHeaders.ETAG) && !headers.containsKey(HttpHeaders.LAST_MODIFIED)
				&& !headers.containsKey(HttpHeaders.EXPIRES)) {
			// responses can contain personal data, so caching is the decision of the application
			putIfAbsent(headers, HttpHeaders.CACHE_CONTROL, "no-store");
		}
		if (secure) {
			putIfAbsent(headers, "Strict-Transport-Security", "max-age=31536000");
		}
	}

	private static void putIfAbsent(MultivaluedMap<String, String> headers, String name, String value) {
		if (!headers.containsKey(name)) {
			headers.put(name, List.of(value));
		}
	}
}
