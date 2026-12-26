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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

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

import jakarta.ws.rs.core.MultivaluedMap;

final class NettyExchange implements Exchange {

	private final Connection connection;
	private final ChannelHandlerContext context;
	private final HttpRequest request;
	private final RequestBody body;
	private final ServerOptions options;
	private final Headers<String> headers = new Headers<>();
	private final boolean keepAlive;
	private ResponseBody responseBody;
	private OutputStream out;

	NettyExchange(Connection connection, ChannelHandlerContext context, HttpRequest request, RequestBody body,
			ServerOptions options) {
		this.connection = connection;
		this.context = context;
		this.request = request;
		this.body = body;
		this.options = options;
		this.keepAlive = HttpUtil.isKeepAlive(request);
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
		int scheme = target.startsWith("/") ? -1 : target.indexOf("://");
		int start = scheme < 0 ? 0 : target.indexOf('/', scheme + 3);
		if (start < 0) {
			return "/";
		}
		int end = target.indexOf('?', start);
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
	public <T> T unwrap(Class<T> type) {
		return type == Channel.class ? type.cast(context.channel()) : type.isInstance(request) ? type.cast(request) : null;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		HttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(status));
		responseHeaders.forEach((name, values) -> response.headers().add(name, values));
		if (length > 0) {
			response.headers().set(HttpHeaderNames.CONTENT_LENGTH, length);
		} else if (length < 0) {
			response.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
		} else if (status >= 200 && status != 204 && status != 304 && !responseHeaders.containsKey("Content-Length")) {
			response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
		}
		if (!keepAlive) {
			response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
		}
		context.write(response);
		if (length == 0) {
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
		context.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
		if (body.finish() && keepAlive) {
			connection.completed(context);
		} else {
			// after everything which was written before
			context.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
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
