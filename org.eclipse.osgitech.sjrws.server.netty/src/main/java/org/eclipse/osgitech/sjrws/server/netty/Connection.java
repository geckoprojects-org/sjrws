/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.netty;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http.TooLongHttpHeaderException;
import io.netty.handler.codec.http.TooLongHttpLineException;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.Future;

/**
 * Receives the requests of a connection one after the other. Only called by the I/O thread, which
 * never waits. Nothing is read from the network before somebody needs it.
 */
final class Connection extends ChannelInboundHandlerAdapter {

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

	/** Requests the next part of the body. Called by any thread. */
	void requestContent(ChannelHandlerContext context) {
		context.executor().execute(() -> read(context));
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

	/** The response is sent and the body is consumed. Called by any thread. */
	void completed(ChannelHandlerContext context) {
		context.executor().execute(() -> {
			if (context.channel().isActive()) {
				next(context, options.idleTimeout());
			}
		});
	}

	@Override
	public void channelRead(ChannelHandlerContext context, Object message) {
		wanted = false;
		if (message instanceof HttpRequest request) {
			if (body != null) {
				// a client which does not wait for the response. No more is read, so its end is not noticed any more
				early = request;
				return;
			}
			start(context, request);
		} else if (message instanceof HttpContent content && body != null) {
			body.received(content);
			if (onDisconnect != null && content instanceof LastHttpContent) {
				// nothing else belongs to this request, so what follows is the next one or the end
				read(context);
			}
		} else {
			ReferenceCountUtil.release(message);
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
		body = new RequestBody(this, context, options.requestTimeout());
		NettyExchange exchange = new NettyExchange(this, context, request, body, options);
		try {
			executor.execute(() -> requests.handle(exchange));
		} catch (RejectedExecutionException e) {
			context.close();
		}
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
		context.close();
	}
}
