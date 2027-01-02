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

import java.io.IOException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.client.netty.NettyConnector.Address;

import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpStatusClass;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;

/** One connection to a server. It belongs to one {@link Exchange}, or waits for the next one. */
final class Connection extends ChannelInboundHandlerAdapter {

	/** How long an unused connection stays open. */
	private static final long KEEP_ALIVE = TimeUnit.SECONDS.toNanos(30);

	private final NettyConnector connector;
	private final Address address;
	private volatile ChannelHandlerContext context;
	/** {@code null} while the connection is not used. Guarded by this. */
	private Exchange exchange;
	/** Whether the connection waits for a request. Guarded by this. */
	private boolean idle;
	private long idleSince;
	private boolean cleanupPlanned;

	/** Only used by the I/O thread. */
	private boolean interim;
	private boolean keepAlive;
	private boolean uploading;
	/** Whether something could not be sent. The connection stays open for the response, but is not used again. */
	private boolean broken;
	/** Whether the connection is free again as soon as nothing else has arrived together with the response. */
	private boolean releasing;
	/** Set by the I/O thread when it writes the current request: what it has read before cannot be the response. */
	private volatile boolean asked;

	Connection(NettyConnector connector, Address address) {
		this.connector = connector;
		this.address = address;
	}

	@Override
	public void handlerAdded(ChannelHandlerContext added) {
		context = added;
	}

	/** @return whether it can be used for another request */
	synchronized boolean take() {
		boolean usable = idle && context.channel().isActive();
		idle = false;
		return usable;
	}

	synchronized void start(Exchange next) {
		asked = false;
		exchange = next;
	}

	private synchronized Exchange exchange() {
		return exchange;
	}

	ChannelFuture write(Object message) {
		Exchange current = exchange();
		ChannelPromise sent = promise(current);
		try {
			context.executor().execute(() -> {
				asked = true;
				context.writeAndFlush(message, sent);
			});
		} catch (RejectedExecutionException e) {
			sent.tryFailure(new IOException("The client is closed", e));
			current.fail(closed());
		}
		return sent;
	}

	/**
	 * Sends a complete request and reads the response. This is one task, so that the I/O thread is only
	 * woken up once.
	 */
	ChannelFuture send(Object message) throws IOException {
		Exchange current = exchange();
		ChannelPromise sent = promise(current);
		try {
			context.executor().execute(() -> {
				asked = true;
				context.writeAndFlush(message, sent);
				context.read();
			});
		} catch (RejectedExecutionException e) {
			throw new IOException("The client is closed", e);
		}
		return sent;
	}

	private ChannelPromise promise(Exchange current) {
		return context.newPromise().addListener(done -> {
			if (!done.isSuccess()) {
				broken = true;
				failIfClosed(current);
			}
		});
	}

	/**
	 * A connection which was closed just before it was used told nobody, so the request would wait until its
	 * timeout. If it is only closed now, what has arrived is processed first, as this is a later task.
	 */
	private void failIfClosed(Exchange current) {
		if (!context.channel().isActive()) {
			try {
				context.executor().execute(() -> current.fail(closed()));
			} catch (RejectedExecutionException e) {
				current.fail(closed());
			}
		}
	}

	private static IOException closed() {
		return new IOException("The connection was closed before the response was complete");
	}

	void read() {
		context.read();
	}

	void close() {
		context.close();
	}

	/**
	 * Closes the connection, unless it was already released and may be used by another request. The I/O
	 * thread decides, as it is the one that releases: between a check and the closing in another thread
	 * the end of the response could arrive, and the next request would get a connection that is closed
	 * under it.
	 */
	void abort(Exchange owner) {
		if (context.executor().inEventLoop()) {
			if (exchange() == owner) {
				context.close();
			}
		} else {
			try {
				context.executor().execute(() -> abort(owner));
			} catch (RejectedExecutionException e) {
				// the connector is closed, and its connections with it
			}
		}
	}

	/** The connection cannot be used again before the request is sent completely. */
	void setUploading(boolean value) {
		context.executor().execute(() -> uploading = value);
	}

	@Override
	public void channelRead(ChannelHandlerContext ctx, Object message) {
		try {
			Exchange current = exchange();
			if (current == null) {
				// nobody asked for this
				releasing = false;
				ctx.close();
			} else if (!asked) {
				// it was on its way before the request, so it is not its response (CWE-444)
				ctx.close();
				current.fail(new IOException("The server sent a response nobody asked for, the connection is not used"));
			} else if (message instanceof HttpObject object) {
				receive(ctx, current, object);
			}
		} finally {
			ReferenceCountUtil.release(message);
		}
	}

	private void receive(ChannelHandlerContext ctx, Exchange current, HttpObject object) {
		if (object.decoderResult().isFailure()) {
			ctx.close();
			current.fail(new IOException("The response is not valid HTTP", object.decoderResult().cause()));
			return;
		}
		if (object instanceof HttpResponse response) {
			interim = response.status().codeClass() == HttpStatusClass.INFORMATIONAL;
			if (!interim) {
				keepAlive = HttpUtil.isKeepAlive(response);
				current.respond(response);
			}
		}
		if (interim) {
			return;
		}
		if (object instanceof HttpContent content && content.content().isReadable()) {
			current.receive(ByteBufUtil.getBytes(content.content()));
		}
		if (object instanceof LastHttpContent) {
			if (keepAlive && !uploading && !broken) {
				// what arrived together with the response is only known when this read is complete
				synchronized (this) {
					exchange = null;
				}
				releasing = true;
			} else {
				synchronized (this) {
					exchange = null;
				}
				ctx.close();
			}
			current.complete();
		}
	}

	private void release(ChannelHandlerContext ctx) {
		synchronized (this) {
			exchange = null;
			idle = true;
			idleSince = System.nanoTime();
			if (!cleanupPlanned) {
				cleanupPlanned = true;
				ctx.executor().schedule(this::closeIfUnused, KEEP_ALIVE, TimeUnit.NANOSECONDS);
			}
		}
		connector.release(address, this);
	}

	private void closeIfUnused() {
		synchronized (this) {
			long rest = idle ? KEEP_ALIVE - (System.nanoTime() - idleSince) : KEEP_ALIVE;
			cleanupPlanned = context.channel().isActive() && rest > 0;
			if (cleanupPlanned) {
				context.executor().schedule(this::closeIfUnused, rest, TimeUnit.NANOSECONDS);
				return;
			}
			idle = false;
		}
		context.close();
	}

	@Override
	public void channelReadComplete(ChannelHandlerContext ctx) {
		if (releasing) {
			releasing = false;
			release(ctx);
		}
		Exchange current = exchange();
		// without a pending read, nobody would notice that the server closes an unused connection
		if (current == null || current.arrived()) {
			ctx.read();
		}
	}

	@Override
	public void channelInactive(ChannelHandlerContext ctx) {
		connector.remove(address, this);
		fail(closed());
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
		fail(cause instanceof IOException io ? io : new IOException(cause));
		ctx.close();
	}

	private void fail(IOException cause) {
		Exchange current = exchange();
		if (current != null) {
			current.fail(cause);
		}
	}
}
