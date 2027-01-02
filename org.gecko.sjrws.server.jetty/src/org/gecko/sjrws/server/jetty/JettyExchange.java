/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.jetty;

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
import org.gecko.sjrws.common.Headers;
import org.gecko.sjrws.server.transport.Exchange;
import org.gecko.sjrws.server.transport.Lingering;
import org.gecko.sjrws.server.transport.Lingering.RequestBody;

import jakarta.ws.rs.core.MultivaluedMap;

final class JettyExchange implements Exchange {

	private final Request request;
	private final Response response;
	private final Callback callback;
	private final Deadline deadline;
	private final Headers<String> headers = new Headers<>();
	private final RequestBody body;
	private final AtomicBoolean ended = new AtomicBoolean();
	private OutputStream out;

	/** Whether the connection ends with the response, although the client may still be sending the request. */
	private boolean lingering;

	/** Whether the client knows the end of the response without being told, because its length is announced. */
	private boolean sized;

	/** @param deadline for the body of the request, {@code null} if the server has its own means */
	JettyExchange(Request request, Response response, Callback callback, Deadline deadline) {
		this.request = request;
		this.response = response;
		this.callback = callback;
		this.deadline = deadline;
		this.body = new RequestBody(() -> {
			InputStream in = Content.Source.asInputStream(request);
			return deadline == null ? in : new TimedBody(in, deadline);
		});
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
	public boolean lingers() {
		return true;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		response.setStatus(status);
		responseHeaders.forEach((name, values) -> values.forEach(v -> response.getHeaders().add(name, v)));
		// a client which waits for the answer to Expect has sent nothing, and reading would ask it to
		lingering = Lingering.announced(responseHeaders) && (body.isOpen() || !headers.containsKey("Expect"));
		if (length > 0) {
			response.getHeaders().put(HttpHeader.CONTENT_LENGTH, length);
		}
		sized = length >= 0;
		if (lingering && length == 0) {
			// sent now, so that the client has the response before the rest of its request is dropped
			response.getHeaders().put(HttpHeader.CONTENT_LENGTH, 0);
		}
		if (length == NO_BODY || lingering && length == 0) {
			// Jetty would announce the length 0 for a response which is complete before its headers are sent
			try (Blocker.Callback sent = Blocker.callback()) {
				response.write(false, BufferUtil.EMPTY_BUFFER, sent);
				sent.block();
			}
		}
		out = length == 0 || length == NO_BODY ? OutputStream.nullOutputStream() : Response.asBufferedOutputStream(request, response);
		// the handler closes the body, which must not complete the response before the request is dropped
		return lingering && length > 0 ? Lingering.unfinished(out) : out;
	}

	@Override
	public void close() {
		Throwable failure = null;
		try {
			if (out != null) {
				if (lingering) {
					linger();
				}
				out.close();
			}
		} catch (IOException e) {
			failure = e;
		}
		end(failure);
	}

	/**
	 * Drops what the client still sends of a request which was answered without reading it. Jetty
	 * closes the connection of such a request when it is told that the exchange is complete, which
	 * resets it: the client would lose the response which it has not read yet. And when the response
	 * is complete, Jetty closes its output and then takes a pause of the client for the end of the
	 * request. So a response with a length is sent, but only completed after the rest was read. The end
	 * of one without a length cannot be sent without completing it: the rest is read after it, as long
	 * as Jetty delivers it.
	 */
	private void linger() throws IOException {
		if (!sized) {
			out.close();
		}
		Lingering.drain(body());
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
