/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.netty;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;

/** The body of a request. Requests the next part from the network only when it is needed. */
final class RequestBody extends InputStream {

	/** An unread rest up to this size is skipped, otherwise the connection is closed. */
	private static final int MAX_SKIPPED = 64 * 1024;

	/** End of the connection. One object for all requests, so it is never released. */
	private static final HttpContent DISCONNECTED = new DefaultLastHttpContent();

	private final Connection connection;
	private final ChannelHandlerContext context;
	private final long deadline;
	private final BlockingQueue<HttpContent> received = new LinkedBlockingQueue<>();
	private volatile boolean continueExpected;
	private ByteBuf current;
	private boolean complete;
	/** Why nothing more comes, although the body is not complete. */
	private String failure;
	private volatile boolean released;

	RequestBody(Connection connection, ChannelHandlerContext context, int timeoutSeconds, boolean empty) {
		this.connection = connection;
		this.context = context;
		this.complete = empty;
		// for the whole body, otherwise a slow client could occupy the server
		this.deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
	}

	/** Until when the client has to send the body, a value of {@link System#nanoTime()}. */
	long deadline() {
		return deadline;
	}

	void expectContinue() {
		continueExpected = true;
	}

	/** Whether the client still waits for the permission to send the body. Must not wait for a thread which reads. */
	boolean isContinueExpected() {
		return continueExpected;
	}

	/** Called by the I/O thread. */
	void received(HttpContent content) {
		received.add(content);
		if (released) {
			releaseReceived();
		}
	}

	/** Called by the I/O thread. */
	void disconnected() {
		received.add(DISCONNECTED);
	}

	/** @return whether there are bytes to read */
	private boolean fill() throws IOException {
		while (current == null || !current.isReadable()) {
			releaseCurrent();
			if (complete) {
				return false;
			}
			if (failure != null) {
				// waiting once more, for example to skip the rest, would only end with the time for the request
				throw new IOException(failure);
			}
			if (continueExpected) {
				continueExpected = false;
				context.writeAndFlush(new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE, Unpooled.EMPTY_BUFFER));
			}
			connection.requestContent(context, this);
			HttpContent content;
			try {
				content = received.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new InterruptedIOException();
			}
			if (content == null || content == DISCONNECTED || content.decoderResult().isFailure()) {
				context.close();
				if (content != null && content != DISCONNECTED) {
					content.release();
				}
				failure = content == null ? "The request takes too long" : "The request is not complete";
				throw new IOException(failure);
			}
			complete = content instanceof LastHttpContent;
			current = content.content();
		}
		return true;
	}

	private void releaseCurrent() {
		if (current != null) {
			current.release();
			current = null;
		}
	}

	@Override
	public synchronized int read() throws IOException {
		return fill() ? current.readUnsignedByte() : -1;
	}

	@Override
	public synchronized int read(byte[] target, int offset, int length) throws IOException {
		if (length == 0) {
			return 0;
		}
		if (!fill()) {
			return -1;
		}
		int count = Math.min(length, current.readableBytes());
		current.readBytes(target, offset, count);
		return count;
	}

	/** Whether everything has been read, so that {@link #finish()} does not wait. */
	synchronized boolean isConsumed() {
		return complete && !continueExpected && (current == null || !current.isReadable());
	}

	/**
	 * Skips the rest, so that the connection can be used for the next request.
	 *
	 * @return false if there is too much of it
	 */
	synchronized boolean finish() {
		try {
			if (continueExpected) {
				// the client may or may not send the body
				return false;
			}
			long skipped = 0;
			while (fill()) {
				skipped += current.readableBytes();
				releaseCurrent();
				if (skipped > MAX_SKIPPED) {
					return false;
				}
			}
			return true;
		} catch (IOException e) {
			return false;
		} finally {
			release();
		}
	}

	/** Returns all buffers to Netty, including those which are still received. */
	synchronized void release() {
		releaseCurrent();
		released = true;
		releaseReceived();
	}

	private void releaseReceived() {
		for (HttpContent content = received.poll(); content != null; content = received.poll()) {
			if (content != DISCONNECTED) {
				content.release();
			}
		}
	}
}
