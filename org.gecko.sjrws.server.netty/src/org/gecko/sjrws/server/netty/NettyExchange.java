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
import java.io.OutputStream;
import java.net.InetSocketAddress;

import javax.net.ssl.SSLSession;

import org.gecko.sjrws.common.Headers;
import org.gecko.sjrws.server.transport.Exchange;
import org.gecko.sjrws.server.transport.ServerOptions;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.ssl.SslHandler;

import jakarta.ws.rs.core.MultivaluedMap;

final class NettyExchange implements Exchange {

	private final Connection connection;
	private final ChannelHandlerContext context;
	private final HttpRequest request;
	private final RequestBody body;
	private final ServerOptions options;
	private final Headers<String> headers = new Headers<>();
	/** HTTP/1.0 has no chunks. */
	private final boolean chunks;
	private boolean keepAlive;
	private ResponseBody responseBody;
	private OutputStream out;

	NettyExchange(Connection connection, ChannelHandlerContext context, HttpRequest request, RequestBody body,
			ServerOptions options) {
		this.connection = connection;
		this.context = context;
		this.request = request;
		this.body = body;
		this.options = options;
		this.chunks = request.protocolVersion().isKeepAliveDefault();
		// an old client only gets what it surely understands, also if it asks for more
		this.keepAlive = chunks && HttpUtil.isKeepAlive(request);
		request.headers().forEach(h -> headers.add(h.getKey(), h.getValue()));
		if (HttpUtil.is100ContinueExpected(request)) {
			body.expectContinue();
		}
	}

	@Override
	public String method() {
		return request.method().name();
	}

	/** The path of the origin form, or of the absolute form which proxies use. */
	@Override
	public String rawPath() {
		String target = request.uri();
		// only at the beginning, otherwise a part of the query would become the path
		int scheme = target.regionMatches(true, 0, "http://", 0, 7) ? 4 : target.regionMatches(true, 0, "https://", 0, 8) ? 5 : -1;
		int query = target.indexOf('?');
		int start = scheme < 0 ? 0 : target.indexOf('/', scheme + 3);
		if (start < 0 || query >= 0 && query < start) {
			return "/";
		}
		int end = query;
		return target.substring(start, end < 0 ? target.length() : end);
	}

	@Override
	public String rawQuery() {
		int start = request.uri().indexOf('?');
		return start < 0 ? null : request.uri().substring(start + 1);
	}

	@Override
	public MultivaluedMap<String, String> headers() {
		return headers;
	}

	@Override
	public InputStream body() {
		return body;
	}

	@Override
	public boolean secure() {
		return options.tls() != null;
	}

	@Override
	public String localAuthority() {
		InetSocketAddress address = (InetSocketAddress) context.channel().localAddress();
		String host = address.getAddress().getHostAddress().replaceFirst("%.*", "");
		return (host.indexOf(':') < 0 ? host : '[' + host + ']') + ':' + address.getPort();
	}

	@Override
	public SSLSession sslSession() {
		SslHandler tls = context.pipeline().get(SslHandler.class);
		return tls == null ? null : tls.engine().getSession();
	}

	@Override
	public <T> T unwrap(Class<T> type) {
		return type == Channel.class ? type.cast(context.channel()) : type.isInstance(request) ? type.cast(request) : null;
	}

	@Override
	public boolean onDisconnect(Runnable listener) {
		connection.watch(context, body, listener);
		return true;
	}

	@Override
	public boolean lingers() {
		return true;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		HttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(status));
		responseHeaders.forEach((name, values) -> response.headers().add(name, values));
		if (length > 0) {
			response.headers().set(HttpHeaderNames.CONTENT_LENGTH, length);
		} else if (length == -1) {
			if (chunks) {
				response.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
			} else {
				// the end of the connection is the end of the body
				keepAlive = false;
			}
		} else if (length == 0) {
			response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
		}
		// the handler asks for the end of the connection, or the client may or may not send the body it announced
		if (response.headers().containsValue(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE, true)
				|| body.isContinueExpected()) {
			keepAlive = false;
		}
		if (!keepAlive) {
			response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
		}
		if (!response.headers().contains(HttpHeaderNames.DATE)) {
			response.headers().set(HttpHeaderNames.DATE, HttpDate.now());
		}
		context.write(response);
		if (length == 0 || length == NO_BODY) {
			out = OutputStream.nullOutputStream();
		} else {
			responseBody = new ResponseBody(context, options.requestTimeout());
			out = responseBody;
		}
		return out;
	}

	@Override
	public void close() {
		try {
			if (out != null) {
				out.close();
			}
		} catch (IOException e) {
			abort();
			return;
		}
		if (keepAlive && body.isConsumed()) {
			body.finish();
			connection.end(context);
			return;
		}
		// the client must not wait for the end of the response while its request is skipped
		context.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
		boolean finished = body.finish();
		if (finished && keepAlive) {
			connection.completed(context);
		} else if (finished) {
			// after everything which was written before
			connection.closeAfter(context, context.writeAndFlush(Unpooled.EMPTY_BUFFER));
		} else {
			connection.linger(context, context.writeAndFlush(Unpooled.EMPTY_BUFFER), body.deadline());
		}
	}

	@Override
	public void abort() {
		context.close();
		if (responseBody != null) {
			responseBody.release();
		}
		body.release();
	}
}
