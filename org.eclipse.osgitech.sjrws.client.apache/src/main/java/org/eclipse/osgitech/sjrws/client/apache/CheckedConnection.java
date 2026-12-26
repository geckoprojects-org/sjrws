/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.apache;

import java.io.IOException;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.hc.client5.http.impl.io.DefaultHttpResponseParserFactory;
import org.apache.hc.client5.http.impl.io.DefaultManagedHttpClientConnection;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.io.HttpMessageParser;
import org.apache.hc.core5.http.io.HttpMessageParserFactory;
import org.apache.hc.core5.http.io.SessionInputBuffer;
import org.apache.hc.core5.io.CloseMode;

/**
 * A connection which is not used again when the server has sent more than its response. Otherwise that
 * data would be taken for the response to the next request (CWE-444). What comes later over TLS and is
 * not decrypted yet is not seen here.
 */
final class CheckedConnection extends DefaultManagedHttpClientConnection {

	private static final AtomicLong IDS = new AtomicLong();

	/** Gets to know the buffer of the connection, which is not accessible otherwise. */
	private static final class Probe implements HttpMessageParserFactory<ClassicHttpResponse> {

		private volatile SessionInputBuffer buffer;

		@Override
		public HttpMessageParser<ClassicHttpResponse> create() {
			HttpMessageParser<ClassicHttpResponse> parser = DefaultHttpResponseParserFactory.INSTANCE.create();
			return (given, in) -> {
				buffer = given;
				return parser.parse(given, in);
			};
		}

		/** The connection has the default settings, so there is nothing to take from the argument. */
		@Override
		@SuppressWarnings("deprecation")
		public HttpMessageParser<ClassicHttpResponse> create(Http1Config config) {
			return create();
		}
	}

	private final Probe probe;

	private CheckedConnection(Probe probe) {
		super("sjrws-" + IDS.incrementAndGet(), null, null, null, null, null, null, probe);
		this.probe = probe;
	}

	static CheckedConnection create(Socket socket) throws IOException {
		CheckedConnection result = new CheckedConnection(new Probe());
		if (socket != null) {
			result.bind(socket);
		}
		return result;
	}

	@Override
	public void sendRequestHeader(ClassicHttpRequest request) throws HttpException, IOException {
		SessionInputBuffer buffer = probe.buffer;
		Socket socket = getSocket();
		if (buffer != null && buffer.length() > 0 || socket != null && socket.getInputStream().available() > 0) {
			close(CloseMode.IMMEDIATE);
			throw new IOException("The server sent data after the end of its previous response. The connection was closed "
					+ "and the request was not sent on it. Check the server and the proxies on the way to it");
		}
		super.sendRequestHeader(request);
	}
}
