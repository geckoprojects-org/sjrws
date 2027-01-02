/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.netty;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import org.gecko.sjrws.client.netty.NettyConnector.Address;
import org.gecko.sjrws.client.netty.NettyConnector.Deadline;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.client.transport.TransportResponse;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;

/**
 * One request and its response. Connects the I/O thread with those which send and receive: they wait
 * until something changes. Data is received ahead of the reader, but only up to a limit: a slow reader slows
 * down the server, and does not fill the memory.
 */
final class Exchange {

	private static final int BUFFER_SIZE = 8 * 1024;
	/** Nothing more is requested while this many bytes wait for the reader. One read can exceed it by its size. */
	private static final int READ_AHEAD = 64 * 1024;
	/** What an array costs besides its content. Counts as well, or a server could fill the memory with tiny chunks. */
	private static final int ARRAY_OVERHEAD = 32;

	private final Connection connection;
	private final ReentrantLock lock = new ReentrantLock();
	private final Condition changed = lock.newCondition();
	/** Everything here is guarded by the lock. */
	private final Deque<byte[]> received = new ArrayDeque<>();
	/** Bytes in {@link #received}, with the overhead of the arrays. */
	private int waiting;
	private HttpResponse response;
	private IOException failure;
	private boolean complete;
	/** Whether the application has closed the body. */
	private boolean closed;
	/** Whether the I/O thread reads, or is going to. */
	private boolean reading = true;

	/** Why the request could not be sent completely. Only used by the thread which sends. */
	private IOException unsent;

	Exchange(Connection connection) {
		this.connection = connection;
	}

	/** Whether a part of the response was received. */
	boolean isAnswered() {
		lock.lock();
		try {
			return response != null;
		} finally {
			lock.unlock();
		}
	}

	TransportResponse send(TransportRequest request, Address address, boolean absolute, Deadline deadline)
			throws IOException, InterruptedException {
		connection.start(this);
		boolean success = false;
		try {
			ChannelFuture whole = null;
			if (request.body() == null || request.body() instanceof ByteArrayInputStream) {
				// all of it is in memory: nothing is copied, and only the response is waited for
				whole = connection.send(head(request, address, absolute, content(request)));
			} else {
				connection.setUploading(true);
				ChannelFuture written = connection.write(head(request, address, absolute, null));
				connection.read();
				upload(request, written, deadline);
			}
			TransportResponse result;
			try {
				result = response(deadline);
			} catch (IOException e) {
				if (whole != null && whole.isDone() && !whole.isSuccess()) {
					unsent = unsent(whole);
				}
				if (unsent != null && !(e instanceof SocketTimeoutException)) {
					// there is no response either, and this is where it began
					unsent.addSuppressed(e);
					throw unsent;
				}
				throw e;
			}
			success = true;
			return result;
		} finally {
			if (!success) {
				connection.abort(this);
			}
		}
	}

	private static ByteBuf content(TransportRequest request) throws IOException {
		if (request.body() == null) {
			return Unpooled.EMPTY_BUFFER;
		}
		byte[] bytes = request.body().readAllBytes();
		if (request.length() >= 0 && request.length() != bytes.length) {
			throw wrongLength(request);
		}
		return Unpooled.wrappedBuffer(bytes);
	}

	private static IOException wrongLength(TransportRequest request) {
		return new IOException("The body does not have the length " + request.length());
	}

	private static IOException unsent(ChannelFuture written) {
		return new IOException("The request could not be sent", written.cause());
	}

	/** @param content all of the body, {@code null} if it is sent later */
	private static HttpRequest head(TransportRequest request, Address address, boolean absolute, ByteBuf content) {
		HttpMethod method = HttpMethod.valueOf(request.method());
		String target = target(request.uri());
		String uri = absolute ? "http://" + address.header() + target : target;
		HttpRequest result = content == null ? new DefaultHttpRequest(HttpVersion.HTTP_1_1, method, uri)
				: new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, method, uri, content);
		request.headers().forEach((name, values) -> result.headers().add(name, values));
		result.headers().set(HttpHeaderNames.HOST, address.header());
		if (request.body() != null) {
			if (request.length() < 0) {
				result.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
			} else {
				result.headers().set(HttpHeaderNames.CONTENT_LENGTH, request.length());
			}
		} else if (method.equals(HttpMethod.POST) || method.equals(HttpMethod.PUT) || method.equals(HttpMethod.PATCH)) {
			result.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
		}
		return result;
	}

	private static String target(URI uri) {
		String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
		return uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
	}

	/** A failure while reading the body closes the connection, so that the request does not look complete. */
	private void upload(TransportRequest request, ChannelFuture head, Deadline deadline) throws IOException, InterruptedException {
		ChannelFuture written = head;
		byte[] buffer = new byte[BUFFER_SIZE];
		long rest = request.length();
		// each write is awaited, so the buffer can be used again
		while (await(written, deadline)) {
			int n = rest == 0 ? -1 : request.body().read(buffer);
			if (n < 0 && rest > 0 || rest >= 0 && n > rest) {
				throw wrongLength(request);
			}
			if (n < 0) {
				connection.setUploading(false);
				await(connection.write(LastHttpContent.EMPTY_LAST_CONTENT), deadline);
				return;
			}
			ByteBuf data = Unpooled.wrappedBuffer(buffer, 0, n);
			if (n == rest) {
				// the server can answer as soon as it has the last byte, so nothing must follow it
				connection.setUploading(false);
				await(connection.write(new DefaultLastHttpContent(data)), deadline);
				return;
			}
			rest = rest < 0 ? rest : rest - n;
			written = connection.write(new DefaultHttpContent(data));
		}
	}

	/**
	 * A request which cannot be sent is no reason to give up: a server which does not want the body
	 * answers and closes the connection, which fails the upload, but its response has arrived or is on
	 * the way. So the response decides, and only without one the request has failed.
	 *
	 * @return {@code false} if the server answered without waiting for the rest of the body, or does
	 *         not take it any more
	 */
	private boolean await(ChannelFuture written, Deadline deadline) throws IOException, InterruptedException {
		if (!written.isDone()) {
			written.addListener(f -> signal());
		}
		lock.lockInterruptibly();
		try {
			while (!written.isDone() && response == null && failure == null) {
				waitForChange(deadline);
			}
			if (response != null) {
				return false;
			}
			if (failure != null) {
				throw failure();
			}
		} finally {
			lock.unlock();
		}
		if (!written.isSuccess()) {
			unsent = unsent(written);
			return false;
		}
		return true;
	}

	private void waitForChange(Deadline deadline) throws IOException, InterruptedException {
		if (!changed.await(deadline.remaining(), TimeUnit.NANOSECONDS)) {
			throw Deadline.timeout(null);
		}
	}

	private TransportResponse response(Deadline deadline) throws IOException, InterruptedException {
		lock.lockInterruptibly();
		try {
			while (response == null) {
				if (failure != null) {
					throw failure();
				}
				waitForChange(deadline);
			}
			Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
			response.headers().forEach(h -> headers.computeIfAbsent(h.getKey(), n -> new ArrayList<>(1)).add(h.getValue()));
			return new TransportResponse(response.status().code(), headers, new Body());
		} finally {
			lock.unlock();
		}
	}

	/** With the stack of the thread which waits, and with the same text instead of the name of the exception before it. */
	private IOException failure() {
		return new IOException(failure.getMessage(), failure);
	}

	private void signal() {
		lock.lock();
		try {
			changed.signalAll();
		} finally {
			lock.unlock();
		}
	}

	/** Nobody is woken up yet, as the rest of the response often comes with the headers. */
	void respond(HttpResponse given) {
		lock.lock();
		try {
			response = given;
		} finally {
			lock.unlock();
		}
	}

	/** Nobody is woken up yet: one read often brings several chunks, and {@link #arrived()} follows. */
	void receive(byte[] bytes) {
		lock.lock();
		try {
			if (closed) {
				return;
			}
			received.add(bytes);
			waiting += bytes.length + ARRAY_OVERHEAD;
		} finally {
			lock.unlock();
		}
	}

	void complete() {
		lock.lock();
		try {
			complete = true;
			changed.signalAll();
		} finally {
			lock.unlock();
		}
	}

	void fail(IOException cause) {
		lock.lock();
		try {
			if (failure == null && !complete) {
				failure = cause;
				changed.signalAll();
			}
		} finally {
			lock.unlock();
		}
	}

	/** Called after each block of data. @return whether more is to be read now */
	boolean arrived() {
		lock.lock();
		try {
			changed.signalAll();
			reading = waiting < READ_AHEAD;
			return reading;
		} finally {
			lock.unlock();
		}
	}

	/** The body of the response. */
	private final class Body extends InputStream {

		private byte[] current = {};
		private int position;

		@Override
		public int read() throws IOException {
			byte[] one = new byte[1];
			return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			Objects.checkFromIndexSize(offset, length, buffer.length);
			if (length == 0) {
				return 0;
			}
			lock.lock();
			try {
				if (closed) {
					throw new IOException("The stream is closed");
				}
				if (position == current.length && !next()) {
					return -1;
				}
				int n = Math.min(length, current.length - position);
				System.arraycopy(current, position, buffer, offset, n);
				position += n;
				return n;
			} finally {
				lock.unlock();
			}
		}

		/** @return {@code false} at the end */
		private boolean next() throws IOException {
			while (received.isEmpty()) {
				if (complete) {
					return false;
				}
				if (closed) {
					throw new IOException("The stream is closed");
				}
				if (failure != null) {
					throw failure();
				}
				try {
					changed.await();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new InterruptedIOException("The thread was interrupted while it read the response");
				}
			}
			current = received.poll();
			position = 0;
			waiting -= current.length + ARRAY_OVERHEAD;
			// not before half of it is used, otherwise each block would wake up the I/O thread
			if (!reading && !complete && waiting <= READ_AHEAD / 2) {
				reading = true;
				connection.read();
			}
			return true;
		}

		@Override
		public int available() {
			lock.lock();
			try {
				return current.length - position + received.stream().mapToInt(b -> b.length).sum();
			} finally {
				lock.unlock();
			}
		}

		@Override
		public void close() {
			lock.lock();
			try {
				closed = true;
				received.clear();
				waiting = 0;
				changed.signalAll();
				if (complete) {
					// the connection may already be used by another request
					return;
				}
				failure = new IOException("The stream is closed");
			} finally {
				lock.unlock();
			}
			connection.abort(Exchange.this);
		}
	}
}
