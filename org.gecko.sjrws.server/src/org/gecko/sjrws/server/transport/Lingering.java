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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

import jakarta.ws.rs.core.MultivaluedMap;

/**
 * What a transport does with the rest of a request whose response says that the connection ends,
 * because the body was not read: the client is usually still sending it. A server which closes a
 * connection with unread bytes resets it, and the client loses the response which it has not read
 * yet. So the transport reads and drops what the client sends, for a limited time and amount, and
 * closes the connection after that. Where its server allows, it does so after the response.
 */
public final class Lingering {

	/** More of a body which nobody wants is not read, also if the client goes on sending. */
	public static final long MAX_BYTES = 64L * 1024 * 1024;

	private Lingering() {
	}

	/**
	 * The body of a request, which is only opened when somebody reads it. A client which sent
	 * {@code Expect: 100-continue} only sends the body when it is told to, and a server does that as soon as the body
	 * is read, or already when it is opened.
	 */
	public static final class RequestBody extends InputStream {

		/** Gets the body from the server. */
		@FunctionalInterface
		public interface Source {
			InputStream open() throws IOException;
		}

		private final Source source;
		private volatile InputStream in;

		public RequestBody(Source source) {
			this.source = source;
		}

		/** Whether somebody has read from it. */
		public boolean isOpen() {
			return in != null;
		}

		private InputStream in() throws IOException {
			InputStream current = in;
			if (current == null) {
				current = source.open();
				in = current;
			}
			return current;
		}

		@Override
		public int read() throws IOException {
			return in().read();
		}

		@Override
		public int read(byte[] target, int offset, int length) throws IOException {
			return in().read(target, offset, length);
		}

		@Override
		public int available() throws IOException {
			return in == null ? 0 : in.available();
		}

		@Override
		public void close() throws IOException {
			if (in != null) {
				in.close();
			}
		}
	}

	/** Whether the response headers of the handler say that the connection ends with this response. */
	public static boolean announced(MultivaluedMap<String, String> responseHeaders) {
		List<String> values = responseHeaders.get("Connection");
		return values != null && values.stream().anyMatch("close"::equalsIgnoreCase);
	}

	/**
	 * A body whose end is not told to the server when it is closed, only everything is sent. For a
	 * server which closes the connection, or at least its output, as soon as a response is complete
	 * whose request it has not read: the client has the whole response if its length was announced,
	 * and the transport completes it when the rest of the request is dropped.
	 */
	public static OutputStream unfinished(OutputStream body) {
		return new OutputStream() {

			@Override
			public void write(int b) throws IOException {
				body.write(b);
			}

			@Override
			public void write(byte[] bytes, int offset, int length) throws IOException {
				body.write(bytes, offset, length);
			}

			@Override
			public void flush() throws IOException {
				body.flush();
			}

			@Override
			public void close() throws IOException {
				body.flush();
			}
		};
	}

	/**
	 * Reads and drops the body until its end, or until {@link #MAX_BYTES} are read. The time is limited
	 * by the stream of the transport, which fails when the client takes too long.
	 *
	 * @return whether the end was reached, so that nothing unread is left
	 */
	public static boolean drain(InputStream body) {
		byte[] buffer = new byte[8 * 1024];
		try {
			long dropped = 0;
			for (int n = body.read(buffer); n >= 0; n = body.read(buffer)) {
				dropped += n;
				if (dropped > MAX_BYTES) {
					return false;
				}
			}
			return true;
		} catch (IOException | RuntimeException e) {
			// the client is gone or too slow, or the server does not let the body be read any more
			return false;
		}
	}
}
