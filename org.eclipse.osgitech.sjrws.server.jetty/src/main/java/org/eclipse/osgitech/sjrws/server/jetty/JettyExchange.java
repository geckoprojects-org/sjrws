/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.jetty;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSession;

import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.io.EndPoint;
import org.eclipse.jetty.io.EofException;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Blocker;
import org.eclipse.jetty.util.BufferUtil;
import org.eclipse.jetty.util.Callback;
import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;

import jakarta.ws.rs.core.MultivaluedMap;

final class JettyExchange implements Exchange {

	private final Request request;
	private final Response response;
	private final Callback callback;
	private final Deadline deadline;
	private final Headers<String> headers = new Headers<>();
	private final AtomicBoolean ended = new AtomicBoolean();
	private InputStream body;
	private OutputStream out;

	/** @param deadline for the body of the request, {@code null} if the server has its own means */
	JettyExchange(Request request, Response response, Callback callback, Deadline deadline) {
		this.request = request;
		this.response = response;
		this.callback = callback;
		this.deadline = deadline;
		for (HttpField field : request.getHeaders()) {
			headers.add(field.getName(), field.getValue() == null ? "" : field.getValue());
		}
	}

	@Override
	public String method() {
		return request.getMethod();
	}

	@Override
	public String rawPath() {
		return request.getHttpURI().getPath();
	}

	@Override
	public String rawQuery() {
		return request.getHttpURI().getQuery();
	}

	@Override
	public MultivaluedMap<String, String> headers() {
		return headers;
	}

	/** Fails if the client takes too long for the body. */
	private static final class TimedBody extends InputStream {

		private final InputStream in;
		private final Deadline deadline;

		TimedBody(InputStream in, Deadline deadline) {
			this.in = in;
			this.deadline = deadline;
		}

		@Override
		public int read() throws IOException {
			deadline.beforeRead();
			try {
				return in.read();
			} finally {
				deadline.afterRead();
			}
		}

		@Override
		public int read(byte[] target, int offset, int length) throws IOException {
			deadline.beforeRead();
			try {
				return in.read(target, offset, length);
			} finally {
				deadline.afterRead();
			}
		}

		@Override
		public int available() throws IOException {
			return in.available();
		}

		@Override
		public void close() throws IOException {
			in.close();
		}
	}

	/** Always the same stream, a second one would not know what the first has read. */
	@Override
	public InputStream body() {
		if (body == null) {
			InputStream in = Content.Source.asInputStream(request);
			body = deadline == null ? in : new TimedBody(in, deadline);
		}
		return body;
	}

	@Override
	public boolean secure() {
		return request.isSecure();
	}

	@Override
	public String localAuthority() {
		String host = Request.getLocalAddr(request);
		return (host.indexOf(':') < 0 || host.startsWith("[") ? host : '[' + host + ']') + ':' + Request.getLocalPort(request);
	}

	@Override
	public SSLSession sslSession() {
		EndPoint.SslSessionData data = request.getConnectionMetaData().getConnection().getEndPoint().getSslSessionData();
		return data == null ? null : data.sslSession();
	}

	@Override
	public <T> T unwrap(Class<T> type) {
		return type.isInstance(request) ? type.cast(request) : type.isInstance(response) ? type.cast(response) : null;
	}

	/**
	 * Jetty reports a stream which the client reset, as HTTP/2 allows. A connection with HTTP/1.1 is not
	 * read while a request is processed, so its end is only noticed when something is written.
	 */
	@Override
	public boolean onDisconnect(Runnable listener) {
		request.addFailureListener(failure -> {
			// a connection on which nothing happens is normal for a suspended request
			if (!ended.get() && !(failure instanceof TimeoutException)) {
				listener.run();
			}
		});
		return false;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		response.setStatus(status);
		responseHeaders.forEach((name, values) -> values.forEach(v -> response.getHeaders().add(name, v)));
		if (length > 0) {
			response.getHeaders().put(HttpHeader.CONTENT_LENGTH, length);
		}
		if (length == NO_BODY) {
			// Jetty would announce the length 0 for a response which is complete before its headers are sent
			try (Blocker.Callback sent = Blocker.callback()) {
				response.write(false, BufferUtil.EMPTY_BUFFER, sent);
				sent.block();
			}
		}
		out = length == 0 || length == NO_BODY ? OutputStream.nullOutputStream() : Response.asBufferedOutputStream(request, response);
		return out;
	}

	@Override
	public void close() {
		Throwable failure = null;
		try {
			if (out != null) {
				out.close();
			}
		} catch (IOException e) {
			failure = e;
		}
		end(failure);
	}

	@Override
	public void abort() {
		end(new EofException("The response is not complete"));
	}

	/** Jetty must be told only once, also if the exchange is aborted after it was closed. */
	private void end(Throwable failure) {
		if (!ended.compareAndSet(false, true)) {
			return;
		}
		if (deadline != null) {
			deadline.requestCompleted();
		}
		if (failure == null) {
			callback.succeeded();
		} else {
			callback.failed(failure);
		}
	}
}
