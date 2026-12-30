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
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.channels.ClosedChannelException;
import java.util.concurrent.atomic.AtomicInteger;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultHttpContent;

/** The body of a response. Waits if the client is slower than the application. */
final class ResponseBody extends OutputStream {

	/**
	 * Every piece is handed to the I/O thread and sent by a system call of its own, so small ones are
	 * expensive. Larger ones than this made large responses slower again. It is also what fits into a TLS record.
	 */
	private static final int BUFFER_SIZE = 16 * 1024;

	private final ChannelHandlerContext context;
	private final int timeoutSeconds;
	private ByteBuf buffer;

	/** How often the I/O thread was told to send, but did not get to it yet. */
	private final AtomicInteger waiting = new AtomicInteger();

	ResponseBody(ChannelHandlerContext context, int timeoutSeconds) {
		this.context = context;
		this.timeoutSeconds = timeoutSeconds;
	}

	@Override
	public void write(int b) throws IOException {
		write(new byte[] { (byte) b }, 0, 1);
	}

	@Override
	public synchronized void write(byte[] bytes, int offset, int length) throws IOException {
		int done = 0;
		while (done < length) {
			if (buffer == null) {
				buffer = context.alloc().buffer(Math.min(BUFFER_SIZE, Math.max(256, length - done)), BUFFER_SIZE);
			}
			int count = Math.min(length - done, buffer.maxWritableBytes());
			buffer.writeBytes(bytes, offset + done, count);
			done += count;
			if (buffer.maxWritableBytes() == 0) {
				send();
			}
		}
	}

	/** Drops what is not sent yet. */
	synchronized void release() {
		if (buffer != null) {
			buffer.release();
			buffer = null;
		}
	}

	private void send() throws IOException {
		if (!context.channel().isActive()) {
			release();
			throw new ClosedChannelException();
		}
		if (buffer == null) {
			flushSoon();
			return;
		}
		ChannelFuture sent = context.write(new DefaultHttpContent(buffer));
		buffer = null;
		flushSoon();
		if (!context.channel().isWritable()) {
			await(sent);
		}
	}

	/**
	 * Sends what is written so far, as soon as the I/O thread gets to it. If more was written until then, all
	 * of it goes out with one system call, for example many small events. The last one sends, as only then
	 * everything has been written. It comes soon, as the writer has to wait when there is too much.
	 */
	private void flushSoon() {
		waiting.incrementAndGet();
		context.executor().execute(() -> {
			if (waiting.decrementAndGet() == 0) {
				context.flush();
			}
		});
	}

	private void await(ChannelFuture sent) throws IOException {
		try {
			if (!sent.await(timeoutSeconds * 1000L)) {
				context.close();
				throw new IOException("The client does not read the response");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException();
		}
		if (!sent.isSuccess()) {
			throw new IOException(sent.cause());
		}
	}

	/** Reports whether the client is still there. */
	@Override
	public synchronized void flush() throws IOException {
		send();
	}

	@Override
	public synchronized void close() throws IOException {
		if (buffer != null) {
			ByteBuf last = buffer;
			buffer = null;
			context.write(new DefaultHttpContent(last));
		}
	}
}
