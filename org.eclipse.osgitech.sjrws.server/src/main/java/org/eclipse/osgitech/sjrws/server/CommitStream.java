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
import java.io.OutputStream;

import org.eclipse.osgitech.sjrws.common.HeaderUtil;
import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.MessageHeaders;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;
import org.eclipse.osgitech.sjrws.common.UriUtil;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;

import jakarta.ws.rs.core.HttpHeaders;

/**
 * Sends the headers as late as possible: a small entity gets a Content-Length, and an error while
 * writing it can still be answered properly.
 */
final class CommitStream extends OutputStream {

	private static final int BUFFER_SIZE = 8 * 1024;

	private final ServerRequest request;
	final boolean head;
	private ResponseImpl response;
	private byte[] buffer;
	private int count;
	private OutputStream out;

	/** Whether a flush has to reach the client. */
	boolean streaming;

	/** Whether the entity was not produced, because nobody gets it. So nothing written does not mean an empty body. */
	boolean skipped;

	CommitStream(ServerRequest request, ResponseImpl response) {
		this.request = request;
		this.response = response;
		// a filter can change the method, but not what the client expects
		this.head = "HEAD".equals(request.exchange.method());
	}

	@Override
	public void write(int b) throws IOException {
		write(new byte[] { (byte) b }, 0, 1);
	}

	@Override
	public void write(byte[] bytes, int offset, int length) throws IOException {
		if (out == null && count + length <= BUFFER_SIZE) {
			if (buffer == null) {
				buffer = new byte[Math.min(BUFFER_SIZE, Math.max(512, length))];
			}
			if (count + length > buffer.length) {
				byte[] larger = new byte[Math.min(BUFFER_SIZE, Math.max(count + length, buffer.length * 2))];
				System.arraycopy(buffer, 0, larger, 0, count);
				buffer = larger;
			}
			System.arraycopy(bytes, offset, buffer, count, length);
			count += length;
			return;
		}
		start();
		if (!head) {
			out.write(bytes, offset, length);
		}
	}

	private void start() throws IOException {
		if (out == null) {
			commit(MessageHeaders.contentLength(response.getMetadata()), false);
			if (count > 0 && !head) {
				out.write(buffer, 0, count);
			}
			buffer = null;
		}
	}

	@Override
	public void flush() throws IOException {
		if (streaming) {
			start();
			out.flush();
		}
	}

	@Override
	public void close() throws IOException {
		if (out == null) {
			commit(count > 0 || !head ? count : unsentLength(), true);
			if (count > 0 && !head) {
				out.write(buffer, 0, count);
			}
			buffer = null;
		}
		out.close();
	}

	/** The length of an entity which was not written for a HEAD request, as far as the application told it. */
	private long unsentLength() {
		long declared = MessageHeaders.contentLength(response.getMetadata());
		return declared >= 0 || skipped ? declared : 0;
	}

	/** Drops what is not sent yet. */
	void reset(ResponseImpl newResponse) {
		response = newResponse;
		count = 0;
	}

	/** @param complete whether the whole response is known, so that nobody reads the request any more */
	private void commit(long length, boolean complete) throws IOException {
		Headers<String> headers = new Headers<>();
		response.getMetadata().forEach((name, values) -> {
			if (name.equalsIgnoreCase(HttpHeaders.CONTENT_LENGTH) || name.equalsIgnoreCase("Transfer-Encoding")) {
				return;
			}
			if (!HeaderUtil.isToken(name)) {
				throw new IllegalArgumentException("Not a valid header name");
			}
			for (Object value : values) {
				headers.add(name, HeaderUtil.checked(HeaderUtil.asString(value)));
			}
		});
		if (headers.containsKey(HttpHeaders.LOCATION)) {
			headers.putSingle(HttpHeaders.LOCATION,
					UriUtil.resolve(request.uriInfo().getBaseUri(), response.getLocation()).toString());
		}
		if (request.vary != null && !headers.containsKey(HttpHeaders.VARY)) {
			headers.putSingle(HttpHeaders.VARY, request.vary);
		}
		if (request.options.securityHeaders()) {
			SecurityHeaders.add(headers, request.exchange.secure());
		}
		int status = response.getStatus();
		boolean bodiless = status < 200 || status == 204 || status == 304;
		if (head && length >= 0 && !bodiless) {
			// what the answer to GET would have
			headers.putSingle(HttpHeaders.CONTENT_LENGTH, Long.toString(length));
		}
		if (request.bodyEnded()) {
			// nothing is left which could be taken for the next request
		} else if (status >= 400 || complete) {
			UnreadBody.discard(request.exchange, request.options, headers, request.bodyUsed());
		} else if (!request.bodyUsed() && UnreadBody.exists(request.exchange)) {
			// The application ignores the body or reads it while it sends the response. Whether the transport
			// can skip the rest is only known when the headers are sent, and it must not close without notice.
			UnreadBody.close(headers);
		}
		request.committed = true;
		out = request.exchange.commit(status, headers, head || bodiless ? Exchange.NO_BODY : length);
	}
}
