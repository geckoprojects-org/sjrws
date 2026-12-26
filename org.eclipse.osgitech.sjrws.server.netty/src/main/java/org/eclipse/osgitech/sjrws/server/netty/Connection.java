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
		timeout = context.executor().schedule(() -> context.close(), seconds, TimeUnit.SECONDS);
		read(context);
	}

	private void read(ChannelHandlerContext context) {
		wanted = true;
		context.read();
	}

	/** Requests the next part of the body. Called by any thread. */
	void requestContent(ChannelHandlerContext context) {
		context.executor().execute(() -> read(context));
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
			timeout.cancel(false);
			if (request.decoderResult().isFailure()) {
				reject(context, status(request.decoderResult().cause()));
				ReferenceCountUtil.release(message);
				return;
			}
			body = new RequestBody(this, context, options.requestTimeout());
			NettyExchange exchange = new NettyExchange(this, context, request, body, options);
			try {
				executor.execute(() -> requests.handle(exchange));
			} catch (RejectedExecutionException e) {
				context.close();
			}
		} else if (message instanceof HttpContent content && body != null) {
			body.received(content);
		} else {
			ReferenceCountUtil.release(message);
		}
	}

	private static HttpResponseStatus status(Throwable cause) {
		return switch (cause) {
		case TooLongHttpHeaderException e -> HttpResponseStatus.REQUEST_HEADER_FIELDS_TOO_LARGE;
		case TooLongHttpLineException e -> HttpResponseStatus.REQUEST_URI_TOO_LONG;
		case null, default -> HttpResponseStatus.BAD_REQUEST;
		};
	}

	private static void reject(ChannelHandlerContext context, HttpResponseStatus status) {
		DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, Unpooled.EMPTY_BUFFER);
		response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0).set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
		context.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
	}

	@Override
	public void channelInactive(ChannelHandlerContext context) {
		timeout.cancel(false);
		if (body != null) {
			body.disconnected();
		}
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
		// usually the client closed the connection or the TLS handshake failed
		context.close();
	}
}
