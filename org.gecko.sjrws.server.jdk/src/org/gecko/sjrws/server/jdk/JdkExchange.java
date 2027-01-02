/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.jdk;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.security.Principal;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSession;

import org.gecko.sjrws.common.Headers;
import org.gecko.sjrws.server.transport.Exchange;
import org.gecko.sjrws.server.transport.Watchdog;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsExchange;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.SecurityContext;

final class JdkExchange implements Exchange, Watchdog.Watched {

	/** Larger writes are split, so that the time for each of them says whether the client still reads. */
	private static final int WRITE_SIZE = 16 * 1024;

	private final HttpExchange exchange;
	private final Headers<String> headers;
	private final Watchdog watchdog;
	private final long timeoutNanos;
	/** Whether the time for the body of the request is watched here. */
	private final boolean bodyTimeout;
	/** Until when the body of the request has to be complete, a value of {@link System#nanoTime()}. */
	private final long bodyEnd;
	private final CountDownLatch ended = new CountDownLatch(1);
	private final AtomicBoolean complete = new AtomicBoolean();
	private volatile boolean broken;

	private final Operation reading = new Operation("The client does not send the request in time");
	private final Operation writing = new Operation("The client does not read the response");

	/**
	 * Something which waits for the client. The server of the JDK has no timeout for a write, only
	 * one for the whole response, which would also end event streams. So the thread is interrupted
	 * if it takes too long. That closes the socket and the server forgets the connection.
	 */
	private static final class Operation {

		private final String failure;
		/** The thread which waits right now. Guarded by this, like the two below. */
		private Thread thread;
		private long end;
		private boolean stuck;

		Operation(String failure) {
			this.failure = failure;
		}

		synchronized void begin(long deadline) {
			thread = Thread.currentThread();
			end = deadline;
		}

		synchronized void done() throws IOException {
			thread = null;
			if (stuck) {
				// the interrupt was meant for this operation only
				Thread.interrupted();
				throw new IOException(failure);
			}
		}

		synchronized void check(long now) {
			if (thread != null && !stuck && now - end >= 0) {
				stuck = true;
				thread.interrupt();
			}
		}
	}

	/**
	 * @param watchdog     ends what takes too long, {@code null} if the server is not ours
	 * @param timeoutNanos how long a part of the response may take, and the body of the request
	 * @param bodyTimeout  whether the server of the JDK has another timeout for the request, or none
	 */
	JdkExchange(HttpExchange exchange, Watchdog watchdog, long timeoutNanos, boolean bodyTimeout) {
		this.exchange = exchange;
		this.headers = Headers.copyOf(exchange.getRequestHeaders());
		this.watchdog = watchdog;
		this.timeoutNanos = timeoutNanos;
		this.bodyTimeout = bodyTimeout && watchdog != null;
		this.bodyEnd = System.nanoTime() + timeoutNanos;
	}

	/** Before a part of the response is sent. */
	private void beforeWrite() {
		if (watchdog != null) {
			writing.begin(System.nanoTime() + timeoutNanos);
		}
	}

	/** After a part of the response was sent or failed. */
	private void afterWrite() throws IOException {
		if (watchdog != null) {
			writing.done();
		}
	}

	@Override
	public void check(long now) {
		reading.check(now);
		writing.check(now);
	}

	/** The body of the request, which has to be complete in time. */
	private final class TimedBody extends InputStream {

		private final InputStream in;

		TimedBody(InputStream in) {
			this.in = in;
		}

		@Override
		public int available() throws IOException {
			return in.available();
		}

		@Override
		public void close() throws IOException {
			reading.begin(bodyEnd);
			try {
				in.close();
			} finally {
				reading.done();
			}
		}

		@Override
		public int read() throws IOException {
			reading.begin(bodyEnd);
			try {
				return in.read();
			} finally {
				reading.done();
			}
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			reading.begin(bodyEnd);
			try {
				return in.read(bytes, offset, length);
			} finally {
				reading.done();
			}
		}
	}

	private final class GuardedBody extends OutputStream {

		private final OutputStream out;

		GuardedBody(OutputStream out) {
			this.out = out;
		}

		@Override
		public void write(int b) throws IOException {
			beforeWrite();
			try {
				out.write(b);
			} finally {
				afterWrite();
			}
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			for (int done = 0; done < length; done += WRITE_SIZE) {
				beforeWrite();
				try {
					out.write(bytes, offset + done, Math.min(WRITE_SIZE, length - done));
				} finally {
					afterWrite();
				}
			}
		}

		@Override
		public void flush() throws IOException {
			beforeWrite();
			try {
				out.flush();
			} finally {
				afterWrite();
			}
		}

		@Override
		public void close() throws IOException {
			beforeWrite();
			try {
				out.close();
			} finally {
				afterWrite();
			}
		}
	}

	@Override
	public String method() {
		return exchange.getRequestMethod();
	}

	@Override
	public String rawPath() {
		return exchange.getRequestURI().getRawPath();
	}

	@Override
	public String rawQuery() {
		return exchange.getRequestURI().getRawQuery();
	}

	@Override
	public MultivaluedMap<String, String> headers() {
		return headers;
	}

	@Override
	public InputStream body() {
		InputStream body = exchange.getRequestBody();
		if (!bodyTimeout) {
			return body;
		}
		watchdog.add(this);
		return new TimedBody(body);
	}

	@Override
	public boolean secure() {
		return exchange instanceof HttpsExchange;
	}

	@Override
	public String localAuthority() {
		InetSocketAddress address = exchange.getLocalAddress();
		String host = address.getAddress().getHostAddress();
		int scope = host.indexOf('%');
		host = scope < 0 ? host : host.substring(0, scope);
		return (host.indexOf(':') < 0 ? host : '[' + host + ']') + ':' + address.getPort();
	}

	@Override
	public SSLSession sslSession() {
		return exchange instanceof HttpsExchange https ? https.getSSLSession() : null;
	}

	@Override
	public SecurityContext securityContext() {
		return exchange.getPrincipal() == null ? null : new User(exchange.getPrincipal(), secure());
	}

	/** A user who was authenticated by the authenticator of the server. */
	private record User(Principal getUserPrincipal, boolean isSecure) implements SecurityContext {

		@Override
		public boolean isUserInRole(String role) {
			return false;
		}

		@Override
		public String getAuthenticationScheme() {
			return BASIC_AUTH;
		}
	}

	@Override
	public <T> T unwrap(Class<T> type) {
		return type.isInstance(exchange) ? type.cast(exchange) : null;
	}

	/**
	 * This server closes the connection as soon as a response is complete whose request was not read to
	 * its end, and it cannot be told to wait: a response without a body is complete with its headers,
	 * and the last chunk of one without a length is written by the same call which ends the request.
	 * So the handler has to drop the rest of a request before the response.
	 */
	@Override
	public boolean lingers() {
		return false;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		responseHeaders.forEach((name, values) -> values.forEach(v -> exchange.getResponseHeaders().add(name, v)));
		// the server closes the connection if one of the streams was never requested
		exchange.getRequestBody();
		if (watchdog != null) {
			watchdog.add(this);
		}
		// 0 means chunked here, and -1 no content: the server then adds no length to the answer to HEAD, to 204 and 304
		boolean empty = length == 0 || length == NO_BODY;
		beforeWrite();
		try {
			exchange.sendResponseHeaders(status, empty ? -1 : length < 0 ? 0 : length);
		} finally {
			afterWrite();
		}
		OutputStream body = exchange.getResponseBody();
		return empty ? OutputStream.nullOutputStream() : watchdog == null ? body : new GuardedBody(body);
	}

	@Override
	public void close() {
		try {
			beforeWrite();
			try {
				// reads what is left of the request, and sends what is left of the response
				exchange.getRequestBody().close();
				exchange.getResponseBody().close();
			} finally {
				afterWrite();
			}
			end(false);
		} catch (IOException e) {
			end(true);
		}
	}

	@Override
	public void abort() {
		end(true);
	}

	/** Only the first call counts, an exchange which was closed completely cannot be aborted any more. */
	private void end(boolean incomplete) {
		if (complete.compareAndSet(false, true)) {
			if (watchdog != null) {
				watchdog.remove(this);
			}
			broken = incomplete;
			ended.countDown();
		}
	}

	/**
	 * Waits for the end of the response, which another thread may send.
	 *
	 * @throws IOException if it is not complete. Only an exception of the handler makes the server
	 *                     forget the connection. {@link HttpExchange#close()} would just close the
	 *                     socket, and after some of them the server accepts no connection any more
	 */
	void awaitEnd() throws IOException {
		try {
			ended.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException();
		}
		if (broken) {
			throw new IOException("The response is not complete");
		}
	}
}
