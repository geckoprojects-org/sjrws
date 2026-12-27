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
import java.io.FilterInputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLSocket;

import org.apache.hc.client5.http.impl.io.DefaultHttpResponseParserFactory;
import org.apache.hc.client5.http.impl.io.DefaultManagedHttpClientConnection;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.impl.io.SocketHolder;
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

	/** The body of a request, which tells when it cannot be read: that is not the fault of the connection. */
	static final class Source extends FilterInputStream {

		/** A failure of the body and not of the connection. Its cause is what the body has thrown. */
		static final class Failure extends IOException {

			private static final long serialVersionUID = 1L;

			Failure(IOException cause) {
				super(cause);
			}
		}

		Source(InputStream body) {
			super(body);
		}

		@Override
		public int read() throws IOException {
			try {
				return super.read();
			} catch (IOException e) {
				throw new Failure(e);
			}
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			try {
				return super.read(buffer, offset, length);
			} catch (IOException e) {
				throw new Failure(e);
			}
		}
	}

	/** Bound while only that is read which has arrived, so that nothing waits for the server. */
	static final ScopedValue<Boolean> ARRIVED = ScopedValue.newInstance();

	/** The streams of a socket, whose input fails instead of waiting while {@link #ARRIVED} is bound. */
	private static final class Streams extends SocketHolder {

		Streams(Socket socket) {
			super(socket);
		}

		Streams(SSLSocket secured, Socket socket) {
			super(secured, socket);
		}

		@Override
		protected InputStream getInputStream(Socket socket) throws IOException {
			return new FilterInputStream(super.getInputStream(socket)) {

				private void check() throws IOException {
					if (ARRIVED.isBound() && in.available() <= 0) {
						throw new IOException("Nothing has arrived");
					}
				}

				@Override
				public int read() throws IOException {
					check();
					return in.read();
				}

				@Override
				public int read(byte[] buffer, int offset, int length) throws IOException {
					check();
					return in.read(buffer, offset, length);
				}
			};
		}
	}

	private final Probe probe;

	/** Why the body of the current request could not be sent, {@code null} if it was or is being sent. */
	private volatile IOException unsent;

	/** The thread which sends the body of a request right now. */
	private volatile Thread sender;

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
	public void bind(Socket socket) throws IOException {
		super.bind(new Streams(socket));
	}

	@Override
	public void bind(SSLSocket secured, Socket socket) throws IOException {
		super.bind(new Streams(secured, socket));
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
		unsent = null;
		super.sendRequestHeader(request);
	}

	/**
	 * A body which cannot be sent is no reason to give up: a server which does not want it answers and
	 * closes the connection, which fails the upload, but its response has arrived or is on the way.
	 * This client reads nothing before the request is sent. So the response is read after the
	 * failure, and only without one the request has failed.
	 */
	@Override
	public void sendRequestEntity(ClassicHttpRequest request) throws HttpException, IOException {
		sender = Thread.currentThread();
		try {
			super.sendRequestEntity(request);
		} catch (Source.Failure | RuntimeException e) {
			// the server waits for the rest and will not answer
			sender = null;
			close(CloseMode.IMMEDIATE);
			throw e;
		} catch (IOException e) {
			unsent = e;
		} finally {
			sender = null;
		}
	}

	/** The connection closes itself when the body cannot be sent, which would drop the response. Others can still cancel. */
	@Override
	public void close(CloseMode mode) {
		if (Thread.currentThread() != sender) {
			super.close(mode);
		}
	}

	@Override
	public void flush() throws IOException {
		if (unsent == null) {
			super.flush();
		}
	}

	@Override
	public ClassicHttpResponse receiveResponseHeader() throws HttpException, IOException {
		IOException failure = unsent;
		if (failure == null) {
			return super.receiveResponseHeader();
		}
		try {
			return super.receiveResponseHeader();
		} catch (HttpException | IOException | RuntimeException e) {
			failure.addSuppressed(e);
			throw failure;
		}
	}

	/** Half a request was sent on this connection, so the pool must not use it again. */
	@Override
	public boolean isConsistent() {
		return unsent == null && super.isConsistent();
	}
}
