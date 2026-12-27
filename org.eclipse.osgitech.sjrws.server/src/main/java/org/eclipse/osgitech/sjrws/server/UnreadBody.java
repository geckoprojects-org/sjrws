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
import org.eclipse.osgitech.sjrws.server.transport.Lingering;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedMap;

/**
 * Handles the body of a request which nobody has read to its end, for example because the request
 * is rejected. If the server just closed the connection, a client which is still sending would not
 * see the response, and another one would use the connection for its next request.
 */
final class UnreadBody {

	private static final long MAX_SKIPPED = 4 * 1024 * 1024;

	private UnreadBody() {
	}

	/**
	 * Skips the body, or announces that the connection will be closed if it is too large. The client
	 * then gets the response while it is still sending, and the transport drops the rest after it. A
	 * transport which cannot do that would reset the connection, and the client would lose the
	 * response: for it the rest is dropped here, before the response.
	 *
	 * @param used whether somebody has already read from the body
	 */
	static void discard(Exchange exchange, ServerOptions options, Headers<String> responseHeaders, boolean used) {
		if (!exists(exchange)) {
			return;
		}
		// without the answer to Expect the client has not sent anything yet
		if (!used && exchange.headers().containsKey("Expect")) {
			close(responseHeaders);
		} else if (!skip(exchange, Math.min(2 * options.maxEntitySize(), MAX_SKIPPED))) {
			if (!exchange.lingers()) {
				Lingering.drain(exchange.body());
			}
			close(responseHeaders);
		}
	}

	/** Whether the request has a body. */
	static boolean exists(Exchange exchange) {
		MultivaluedMap<String, String> headers = exchange.headers();
		String length = headers.getFirst(HttpHeaders.CONTENT_LENGTH);
		return length == null ? headers.containsKey("Transfer-Encoding") : !"0".equals(length);
	}

	/** Announces that the connection will be closed, so that the client does not use it for its next request. */
	static void close(Headers<String> responseHeaders) {
		responseHeaders.putSingle("Connection", "close");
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
