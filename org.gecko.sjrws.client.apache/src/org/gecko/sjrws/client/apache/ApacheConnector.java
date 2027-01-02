/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.apache;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.routing.RoutingSupport;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.AbstractHttpEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.pool.PoolStats;
import org.apache.hc.core5.util.TimeValue;
import org.gecko.sjrws.client.apache.Deadlines.Call;
import org.gecko.sjrws.client.transport.ClientTransport.Connector;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.client.transport.TransportResponse;

/** Sends the requests of a client. */
final class ApacheConnector implements Connector {

	/** Bytes. More than this is not read only to keep a connection. */
	private static final int MAX_REST = 8 * 1024;

	/** Returns the connection at the end of the body, and terminates it if it is closed before. */
	private static final class Body extends FilterInputStream {

		private final HttpUriRequestBase request;
		private final ClassicHttpResponse response;
		private volatile boolean complete;
		private final AtomicBoolean reading = new AtomicBoolean();
		/** After a failure the stream of the library reports an end which is none. */
		private volatile boolean failed;

		Body(InputStream in, HttpUriRequestBase request, ClassicHttpResponse response) {
			super(in);
			this.request = request;
			this.response = response;
		}

		private int complete(int n) {
			complete |= n < 0;
			return n;
		}

		/** A stream is read by one thread at a time, and never while its rest is taken at the end. */
		private void begin() throws IOException {
			if (!reading.compareAndSet(false, true)) {
				throw new IOException("The body is read by another thread or was closed");
			}
		}

		@Override
		public int read() throws IOException {
			begin();
			try {
				return complete(super.read());
			} catch (IOException | RuntimeException e) {
				failed = true;
				throw e;
			} finally {
				reading.set(false);
			}
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			begin();
			try {
				return complete(super.read(buffer, offset, length));
			} catch (IOException | RuntimeException e) {
				failed = true;
				throw e;
			} finally {
				reading.set(false);
			}
		}

		@Override
		public void close() throws IOException {
			// a thread which waits in a read is not disturbed, its connection ends
			if (complete || !failed && reading.compareAndSet(false, true) && endArrived()) {
				response.close();
			} else {
				// Closes the connection and takes it out of the pool. Closing the response would read the rest of the
				// body, at the same time as a thread which still reads it.
				request.cancel();
			}
		}

		/**
		 * Reads the rest of a body which is already there. An application which knows the last part of a
		 * stream closes it without asking for the end, which usually has arrived by then: without it the
		 * connection cannot be used again. Nothing is waited for.
		 */
		private boolean endArrived() {
			try {
				return ScopedValue.where(CheckedConnection.ARRIVED, true).call(() -> {
					byte[] rest = new byte[1024];
					for (int total = 0; total <= MAX_REST; total += rest.length) {
						if (complete(in.read(rest, 0, rest.length)) < 0) {
							return true;
						}
					}
					return false;
				});
			} catch (IOException | RuntimeException e) {
				// it has not arrived or is not valid
				return false;
			}
		}
	}

	/**
	 * The entity of a request. One which is in memory is sent with one write: the entity of Apache copies
	 * every stream in pieces of 4 KB, each of which goes through the buffer of the connection.
	 */
	private static final class Entity extends AbstractHttpEntity {

		/** Bytes. As much as the client hands over at once of an entity which is written while it is sent. */
		private static final int PIECE = 8 * 1024;

		private final InputStream body;
		private final InputStream checked;
		private final long length;

		Entity(InputStream body, long length) {
			super((ContentType) null, null);
			this.body = body;
			this.checked = new CheckedConnection.Source(body);
			this.length = length;
		}

		@Override
		public void writeTo(OutputStream out) throws IOException {
			if (body instanceof ByteArrayInputStream) {
				body.transferTo(out);
				return;
			}
			byte[] buffer = new byte[PIECE];
			for (int n = checked.read(buffer); n >= 0; n = checked.read(buffer)) {
				out.write(buffer, 0, n);
			}
		}

		@Override
		public InputStream getContent() {
			return checked;
		}

		@Override
		public long getContentLength() {
			return length;
		}

		@Override
		public boolean isStreaming() {
			return true;
		}

		@Override
		public void close() throws IOException {
			body.close();
		}
	}

	/** The request which the current thread sends. */
	static final ScopedValue<Call> CALL = ScopedValue.newInstance();

	private final CloseableHttpClient http;
	final PoolingHttpClientConnectionManager connections;
	/** Nanoseconds, zero for no limit. */
	private final long readTimeout;
	/** {@code null} without a read timeout. */
	private final Deadlines deadlines;
	private final TimeValue keepAlive;
	private final AtomicBoolean cleaning = new AtomicBoolean();
	private volatile Thread cleaner;

	ApacheConnector(CloseableHttpClient http, PoolingHttpClientConnectionManager connections, Duration readTimeout,
			TimeValue keepAlive) {
		this.keepAlive = keepAlive;
		this.http = http;
		this.connections = connections;
		this.readTimeout = readTimeout.toNanos();
		this.deadlines = readTimeout.isZero() ? null : new Deadlines(this.readTimeout);
	}

	/**
	 * The thread of the caller does the exchange, like it would with a plain socket: no other thread has
	 * to run before the response is there. An interrupt ends it, because the sockets are channels. The
	 * time is watched by {@link Deadlines}.
	 */
	@Override
	public TransportResponse send(TransportRequest given) throws IOException, InterruptedException {
		HttpUriRequestBase request = new HttpUriRequestBase(given.method(), given.uri());
		given.headers().forEach((name, values) -> values.forEach(v -> request.addHeader(name, v)));
		if (given.body() != null) {
			request.setEntity(new Entity(given.body(), given.length()));
		}
		Call call = new Call(request, given.body(), System.nanoTime() + readTimeout);
		if (deadlines != null) {
			deadlines.add(call);
		}
		ClassicHttpResponse response;
		try (InputStream body = given.body()) {
			HttpHost host = RoutingSupport.determineHost(request);
			response = ScopedValue.where(CALL, call).<ClassicHttpResponse, IOException>call(() -> http.executeOpen(host, request, null));
		} catch (IOException | HttpException | RuntimeException | LinkageError e) {
			boolean timely = call.finish();
			if (Thread.interrupted()) {
				request.cancel();
				throw new InterruptedException();
			} else if (!timely) {
				throw timeout(null);
			}
			Throwable cause = e instanceof CheckedConnection.Source.Failure ? e.getCause() : e;
			throw cause instanceof SocketTimeoutException ? timeout(cause) : new IOException(cause);
		} finally {
			if (deadlines != null) {
				deadlines.remove(call);
			}
		}
		if (!call.finish()) {
			// it came too late, and its connection is being closed
			request.cancel();
			throw timeout(null);
		}
		if (cleaning.compareAndSet(false, true)) {
			cleaner = Thread.ofVirtual().name("sjrws-client-apache-idle").start(this::closeIdle);
		}
		return convert(request, response);
	}

	private static SocketTimeoutException timeout(Throwable cause) {
		SocketTimeoutException result = new SocketTimeoutException("Timeout while waiting for the response");
		result.initCause(cause);
		return result;
	}

	private static TransportResponse convert(HttpUriRequestBase request, ClassicHttpResponse response) throws IOException {
		Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		for (Header header : response.getHeaders()) {
			headers.computeIfAbsent(header.getName(), n -> new ArrayList<>(1)).add(header.getValue());
		}
		InputStream content = response.getEntity() == null ? null : response.getEntity().getContent();
		if (content == null) {
			response.close();
		}
		return new TransportResponse(response.getCode(), headers,
				content == null ? InputStream.nullInputStream() : new Body(content, request, response));
	}

	/** Runs in a thread of its own, which only exists while there are connections. */
	private void closeIdle() {
		try {
			do {
				Thread.sleep(keepAlive.toMilliseconds());
				connections.closeIdle(keepAlive);
				if (isEmpty()) {
					cleaning.set(false);
				}
				// a request which has just opened a connection may have seen that this thread runs
			} while (cleaning.get() || !isEmpty() && cleaning.compareAndSet(false, true));
		} catch (InterruptedException e) {
			// the client is closed
		}
	}

	private boolean isEmpty() {
		PoolStats stats = connections.getTotalStats();
		return stats.getAvailable() + stats.getLeased() == 0;
	}

	/** Characters from U+0080 to U+009F would arrive as question marks. */
	@Override
	public boolean sendsInHeader(char character) {
		return character < 0x80 || character > 0x9f;
	}

	@Override
	public void close() {
		if (deadlines != null) {
			deadlines.close();
		}
		Thread running = cleaner;
		if (running != null) {
			running.interrupt();
		}
		http.close(CloseMode.IMMEDIATE);
	}
}
