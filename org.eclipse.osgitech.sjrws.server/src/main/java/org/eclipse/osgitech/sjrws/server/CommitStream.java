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

import jakarta.ws.rs.core.HttpHeaders;

/**
 * Sends the headers as late as possible: a small entity gets a Content-Length, and an error while
 * writing it can still be answered properly.
 */
final class CommitStream extends OutputStream {

	private static final int BUFFER_SIZE = 8 * 1024;

	private final ServerRequest request;
	private final boolean head;
	private ResponseImpl response;
	private byte[] buffer;
	private int count;
	private OutputStream out;

	/** Whether a flush has to reach the client. */
	boolean streaming;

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
			commit(MessageHeaders.contentLength(response.getMetadata()));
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
			commit(count);
			if (count > 0 && !head) {
				out.write(buffer, 0, count);
			}
			buffer = null;
		}
		out.close();
	}

	/** Drops what is not sent yet. */
	void reset(ResponseImpl newResponse) {
		response = newResponse;
		count = 0;
	}

	private void commit(long length) throws IOException {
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
		if (head && length > 0) {
			headers.putSingle(HttpHeaders.CONTENT_LENGTH, Long.toString(length));
		}
		if (response.getStatus() >= 400) {
			UnreadBody.discard(request.exchange, request.options, headers);
		}
		request.committed = true;
		out = request.exchange.commit(response.getStatus(), headers, head ? 0 : length);
	}
}
