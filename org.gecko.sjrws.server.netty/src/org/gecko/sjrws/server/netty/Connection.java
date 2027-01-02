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

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.gecko.sjrws.server.transport.Lingering;
import org.gecko.sjrws.server.transport.RequestHandler;
import org.gecko.sjrws.server.transport.ServerOptions;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.socket.DuplexChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http.TooLongHttpHeaderException;
import io.netty.handler.codec.http.TooLongHttpLineException;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.Future;

/**
 * Receives the requests of a connection one after the other. Only called by the I/O thread, which
 * never waits. Nothing is read from the network before somebody needs it.
 */
final class Connection extends ChannelInboundHandlerAdapter {

	private static final Logger LOG = System.getLogger(Connection.class.getName());

	/** When the next warning about missing memory may be logged, a value of {@link System#nanoTime()}. */
	private static final AtomicLong NEXT_WARNING = new AtomicLong(System.nanoTime());

	private final RequestHandler requests;
	private final ServerOptions options;
	private final Executor executor;
	private RequestBody body;
	private Future<?> timeout;

	/** Whether somebody waits for a message. */
	private boolean wanted;

	/** Whether the next request is only read when the client has taken the responses so far. */
	private boolean blocked;

	/** Called if the connection ends before the response of the current request is complete. */
	private Runnable onDisconnect;

	/** The next request, which arrived while the connection was watched for its end. */
	private HttpRequest early;

	/** Whether the last part of the body of the current request has arrived. */
	private boolean bodyComplete;

	/** Whether the rest of a request is dropped, which was answered without reading it. */
	private boolean lingering;

	/** How much may still be dropped. */
	private long lingerBytes;

	Connection(RequestHandler requests, ServerOptions options, Executor executor) {
		this.requests = requests;
		this.options = options;
		this.executor = executor;
	}

	@Override
	public void channelActive(ChannelHandlerContext context) {
		next(context, options.requestTimeout());
	}

	/**
	 * Waits for the next request.
	 *
	 * @param seconds until its headers must be complete, so that a slow client cannot keep the connection
	 */
	private void next(ChannelHandlerContext context, int seconds) {
		body = null;
		onDisconnect = null;
		if (early != null) {
			HttpRequest request = early;
			early = null;
			start(context, request);
			return;
		}
		timeout = context.executor().schedule(() -> context.close(), seconds, TimeUnit.SECONDS);
		// a client which sends requests but reads no response would otherwise fill the memory with responses
		blocked = !context.channel().isWritable();
		if (!blocked) {
			read(context);
		}
	}

	@Override
	public void channelWritabilityChanged(ChannelHandlerContext context) {
		if (blocked && context.channel().isWritable()) {
			blocked = false;
			read(context);
		}
		context.fireChannelWritabilityChanged();
	}

	private void read(ChannelHandlerContext context) {
		wanted = true;
		context.read();
	}

	/**
	 * Requests the next part of the body, unless all of it has arrived, for example because the
	 * connection is watched. What is read then belongs to the next request, and the body would take its
	 * end away from it. Called by any thread.
	 */
	void requestContent(ChannelHandlerContext context, RequestBody current) {
		context.executor().execute(() -> {
			if (body == current && !bodyComplete) {
				read(context);
			}
		});
	}

	/**
	 * Tells when the client closes the connection while its request is suspended. That is only noticed
	 * by reading. So the end of the request is read, and at most the head of the next one, which is kept
	 * until its turn. Called by any thread.
	 */
	void watch(ChannelHandlerContext context, RequestBody current, Runnable listener) {
		context.executor().execute(() -> {
			if (body != current) {
				// already complete
				return;
			}
			if (!context.channel().isActive()) {
				listener.run();
				return;
			}
			onDisconnect = listener;
			if (early == null) {
				read(context);
			}
		});
	}

	/** Reading can end without a message, for example if it was requested at the end of the previous one. */
	@Override
	public void channelReadComplete(ChannelHandlerContext context) {
		if (wanted) {
			context.read();
		}
	}

	/**
	 * Sends the end of the response and reads the next request, as the body of this one is consumed. This
	 * is one task, so that the I/O thread is only woken up once. Called by any thread.
	 */
	void end(ChannelHandlerContext context) {
		context.executor().execute(() -> {
			context.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
			nextIfOpen(context);
		});
	}

	/** The response is sent and the body is consumed. Called by any thread. */
	void completed(ChannelHandlerContext context) {
		context.executor().execute(() -> nextIfOpen(context));
	}

	private void nextIfOpen(ChannelHandlerContext context) {
		if (context.channel().isActive()) {
			next(context, options.idleTimeout());
		}
	}

	@Override
	public void channelRead(ChannelHandlerContext context, Object message) {
		wanted = false;
		if (lingering) {
			drop(context, message);
		} else if (message instanceof HttpRequest request) {
			if (body != null) {
				// a client which does not wait for the response. No more is read, so its end is not noticed any more
				early = request;
				return;
			}
			start(context, request);
		} else if (message instanceof HttpContent content && body != null) {
			bodyComplete = content instanceof LastHttpContent;
			body.received(content);
			if (onDisconnect != null && content instanceof LastHttpContent) {
				// nothing else belongs to this request, so what follows is the next one or the end
				read(context);
			}
		} else {
			ReferenceCountUtil.release(message);
			// the end of a request without a body, which nobody waited for. The next request follows
			read(context);
		}
	}

	private void start(ChannelHandlerContext context, HttpRequest request) {
		if (timeout != null) {
			timeout.cancel(false);
		}
		if (request.decoderResult().isFailure()) {
			reject(context, status(request.decoderResult().cause()));
			return;
		}
		if (request.protocolVersion().majorVersion() != 1) {
			reject(context, HttpResponseStatus.HTTP_VERSION_NOT_SUPPORTED);
			return;
		}
		// required by RFC 9112, section 3.2
		if (request.protocolVersion().isKeepAliveDefault() && !request.headers().contains(HttpHeaderNames.HOST)) {
			reject(context, HttpResponseStatus.BAD_REQUEST);
			return;
		}
		if (ambiguousLength(request.headers())) {
			// here and not later, as a busy server answers without a look at the headers, and would go on with the rest
			reject(context, HttpResponseStatus.BAD_REQUEST);
			return;
		}
		bodyComplete = false;
		// the thread of the request need not ask for a body which is not there
		boolean empty = !request.headers().contains(HttpHeaderNames.CONTENT_LENGTH)
				&& !request.headers().contains(HttpHeaderNames.TRANSFER_ENCODING);
		body = new RequestBody(this, context, options.requestTimeout(), empty);
		NettyExchange exchange = new NettyExchange(this, context, request, body, options);
		try {
			executor.execute(() -> requests.handle(exchange));
		} catch (RejectedExecutionException e) {
			context.close();
		}
	}

	/**
	 * Whether a proxy in front of the server could see another end of the request (CWE-444): with two lengths, or with a
	 * transfer coding other than chunked, whose end nobody knows, see RFC 9112, section 6.3.
	 */
	private static boolean ambiguousLength(HttpHeaders headers) {
		List<String> codings = headers.getAll(HttpHeaderNames.TRANSFER_ENCODING);
		return !codings.isEmpty() && (headers.contains(HttpHeaderNames.CONTENT_LENGTH) || codings.size() != 1
				|| !HttpHeaderValues.CHUNKED.contentEqualsIgnoreCase(codings.get(0).strip()));
	}

	private static HttpResponseStatus status(Throwable cause) {
		return switch (cause) {
		case TooLongHttpHeaderException e -> HttpResponseStatus.REQUEST_HEADER_FIELDS_TOO_LARGE;
		case TooLongHttpLineException e -> HttpResponseStatus.REQUEST_URI_TOO_LONG;
		case null, default -> HttpResponseStatus.BAD_REQUEST;
		};
	}

	private void reject(ChannelHandlerContext context, HttpResponseStatus status) {
		DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, Unpooled.EMPTY_BUFFER);
		response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0).set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
				.set(HttpHeaderNames.DATE, HttpDate.now());
		closeAfter(context, context.writeAndFlush(response));
	}

	/**
	 * Closes the connection when everything is sent. A client which does not read it must not keep
	 * the connection for ever, so it is also closed after the time for a request. Called by any thread.
	 */
	void closeAfter(ChannelHandlerContext context, ChannelFuture sent) {
		sent.addListener(ChannelFutureListener.CLOSE);
		if (!sent.isDone()) {
			Future<?> late = context.executor().schedule(() -> context.close(), options.requestTimeout(), TimeUnit.SECONDS);
			// also when the connection is closed, which fails what is not sent
			sent.addListener(done -> late.cancel(false));
		}
	}

	/**
	 * Ends a connection whose request was answered before the client has sent all of it. Closing it at
	 * once would reset it, and the client would lose the response which it has not read yet. So only the
	 * output is closed when the response is sent, and what the client still sends is dropped, until the
	 * request is complete, the client closes the connection or a limit is reached. Called by any thread.
	 *
	 * @param deadline until when the client has to send the request, a value of {@link System#nanoTime()}
	 */
	void linger(ChannelHandlerContext context, ChannelFuture sent, long deadline) {
		// a client which does not read the response must not keep the connection for ever
		Future<?> unread = context.executor().schedule(() -> context.close(), options.requestTimeout(), TimeUnit.SECONDS);
		sent.addListener(done -> {
			unread.cancel(false);
			long nanos = deadline - System.nanoTime();
			if (!done.isSuccess() || bodyComplete || nanos <= 0 || !context.channel().isActive()) {
				context.close();
				return;
			}
			timeout = context.executor().schedule(() -> context.close(), nanos, TimeUnit.NANOSECONDS);
			lingering = true;
			lingerBytes = Lingering.MAX_BYTES;
			early = null;
			shutdownOutput(context);
			read(context);
		});
	}

	/** Tells the client that nothing follows the response, while the server still reads. */
	private static void shutdownOutput(ChannelHandlerContext context) {
		SslHandler tls = context.pipeline().get(SslHandler.class);
		if (tls != null) {
			// the end of the encrypted stream, which a client needs to tell the end from an attack
			tls.closeOutbound().addListener(done -> shutdownSocketOutput(context));
		} else {
			shutdownSocketOutput(context);
		}
	}

	private static void shutdownSocketOutput(ChannelHandlerContext context) {
		if (context.channel() instanceof DuplexChannel socket && socket.isActive()) {
			socket.shutdownOutput().addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
		}
	}

	private void drop(ChannelHandlerContext context, Object message) {
		boolean last = message instanceof LastHttpContent;
		if (message instanceof HttpContent content) {
			lingerBytes -= content.content().readableBytes();
		}
		ReferenceCountUtil.release(message);
		// a message which is no content is the next request, which is not answered any more
		if (last || lingerBytes < 0 || !(message instanceof HttpContent)) {
			context.close();
		} else {
			read(context);
		}
	}

	@Override
	public void channelInactive(ChannelHandlerContext context) {
		if (timeout != null) {
			timeout.cancel(false);
		}
		if (body != null) {
			body.disconnected();
		}
		early = null;
		Runnable listener = onDisconnect;
		onDisconnect = null;
		if (listener != null) {
			listener.run();
		}
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
		// usually the client closed the connection or the TLS handshake failed
		if (cause instanceof OutOfMemoryError) {
			warnOfMemory(cause);
		}
		context.close();
	}

	/** Not for each connection, as all of them fail when the memory is used up. */
	private static void warnOfMemory(Throwable cause) {
		long now = System.nanoTime();
		long next = NEXT_WARNING.get();
		if (now - next >= 0 && NEXT_WARNING.compareAndSet(next, now + TimeUnit.MINUTES.toNanos(1))) {
			LOG.log(Level.WARNING, "Connections are closed without a response, because no memory is left for what they send. Allow more with "
					+ "-XX:MaxDirectMemorySize, which is as much as the heap by default, or fewer connections with sjrws.max.connections. "
					+ "This is logged once a minute at most", cause);
		}
	}
}
