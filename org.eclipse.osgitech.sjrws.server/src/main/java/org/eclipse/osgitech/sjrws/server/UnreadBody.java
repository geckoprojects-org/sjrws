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

import java.io.IOException;
import java.io.InputStream;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedMap;

/**
 * Handles the body of a request which is rejected without reading it. If the server just closed the
 * connection, a client which is still sending would not see the response, and another one would use
 * the connection for its next request.
 */
final class UnreadBody {

	private static final long MAX_SKIPPED = 4 * 1024 * 1024;

	private UnreadBody() {
	}

	/** Skips the body, or announces that the connection will be closed if it is too large. */
	static void discard(Exchange exchange, ServerOptions options, Headers<String> responseHeaders) {
		MultivaluedMap<String, String> headers = exchange.headers();
		String length = headers.getFirst(HttpHeaders.CONTENT_LENGTH);
		if (length == null && !headers.containsKey("Transfer-Encoding") || "0".equals(length)) {
			return;
		}
		// without the answer to Expect the client has not sent anything yet
		if (headers.containsKey("Expect") || !skip(exchange, Math.min(2 * options.maxEntitySize(), MAX_SKIPPED))) {
			responseHeaders.putSingle("Connection", "close");
		}
	}

	private static boolean skip(Exchange exchange, long limit) {
		byte[] buffer = new byte[4 * 1024];
		try {
			InputStream body = exchange.body();
			long skipped = 0;
			for (int n = body.read(buffer); n >= 0; n = body.read(buffer)) {
				skipped += n;
				if (skipped > limit) {
					return false;
				}
			}
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
