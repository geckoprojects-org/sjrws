/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.servlet;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.Principal;
import java.security.cert.X509Certificate;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSession;

import org.gecko.sjrws.common.Headers;
import org.gecko.sjrws.server.transport.Exchange;
import org.gecko.sjrws.server.transport.Lingering;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.SecurityContext;

final class ServletExchange implements Exchange {

	private final HttpServletRequest request;
	private final HttpServletResponse response;
	private final Headers<String> headers = new Headers<>();
	private AsyncContext async;
	private final AtomicBoolean ended = new AtomicBoolean();
	private volatile boolean aborted;

	/** Whether somebody asked for the body of the request. */
	private boolean bodyRequested;

	/** Whether the connection ends with the response, although the client may still be sending the request. */
	private boolean lingering;

	/** The body of the response, {@code null} if it has none or if the handler completes it. */
	private OutputStream unfinished;

	ServletExchange(HttpServletRequest request, HttpServletResponse response) {
		this.request = request;
		this.response = response;
		for (Enumeration<String> names = request.getHeaderNames(); names.hasMoreElements();) {
			String name = names.nextElement();
			for (Enumeration<String> values = request.getHeaders(name); values.hasMoreElements();) {
				headers.add(name, values.nextElement());
			}
		}
	}

	/** Called at the end of the servlet. An exception is the only way to end the connection. */
	void returned() throws IOException {
		if (aborted && async == null) {
			throw new IOException("The response is not complete");
		}
	}

	@Override
	public String method() {
		return request.getMethod();
	}

	@Override
	public String rawPath() {
		return request.getRequestURI();
	}

	@Override
	public String rawQuery() {
		return request.getQueryString();
	}

	@Override
	public MultivaluedMap<String, String> headers() {
		return headers;
	}

	@Override
	public InputStream body() {
		bodyRequested = true;
		try {
			return request.getInputStream();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Override
	public boolean secure() {
		return request.isSecure();
	}

	@Override
	public String localAuthority() {
		String host = request.getLocalAddr();
		return (host.indexOf(':') < 0 || host.startsWith("[") ? host : '[' + host + ']') + ':' + request.getLocalPort();
	}

	/** The user of the container, who can be authenticated by a filter. */
	private record ContainerSecurity(HttpServletRequest request) implements SecurityContext {

		@Override
		public Principal getUserPrincipal() {
			return request.getUserPrincipal();
		}

		@Override
		public boolean isUserInRole(String role) {
			return request.isUserInRole(role);
		}

		@Override
		public boolean isSecure() {
			return request.isSecure();
		}

		@Override
		public String getAuthenticationScheme() {
			return request.getAuthType();
		}
	}

	/** The servlet API has no name for the session. Some containers offer it with this one, others like Jetty do not. */
	@Override
	public SSLSession sslSession() {
		return request.getAttribute("jakarta.servlet.request.ssl_session") instanceof SSLSession session ? session : null;
	}

	/** The container has verified them. */
	@Override
	public X509Certificate[] clientCertificates() {
		return request.getAttribute("jakarta.servlet.request.X509Certificate") instanceof X509Certificate[] chain
				&& chain.length > 0 ? chain : null;
	}

	@Override
	public SecurityContext securityContext() {
		return new ContainerSecurity(request);
	}

	@Override
	public <T> T unwrap(Class<T> type) {
		return type.isInstance(request) ? type.cast(request) : type.isInstance(response) ? type.cast(response) : null;
	}

	@Override
	public void suspend() {
		async = request.startAsync();
		// timeouts are handled by the asynchronous response
		async.setTimeout(0);
	}

	/** Whether and when a container reports a client which is gone is up to it, most do it only for a failed write. */
	@Override
	public boolean onDisconnect(Runnable listener) {
		async.addListener(new AsyncListener() {

			@Override
			public void onError(AsyncEvent event) {
				if (!ended.get()) {
					listener.run();
				}
			}

			@Override
			public void onComplete(AsyncEvent event) {
				// the normal end, unless somebody else has completed the request
				endedByTheContainer();
			}

			@Override
			public void onTimeout(AsyncEvent event) {
				// This exchange sets none, see suspend(), but a filter of somebody else can. The container
				// answers such a request itself.
				endedByTheContainer();
			}

			/**
			 * The request is over although this exchange has not ended it. For the handler that is the
			 * same as a client which is gone: nobody can get a response any more, so it releases the
			 * request and tells the application. Nothing is written or completed afterwards, the
			 * container may already use its objects for another request.
			 */
			private void endedByTheContainer() {
				if (ended.compareAndSet(false, true)) {
					listener.run();
				}
			}

			@Override
			public void onStartAsync(AsyncEvent event) {
				// only this exchange starts it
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
		for (Map.Entry<String, List<String>> header : responseHeaders.entrySet()) {
			for (String value : header.getValue()) {
				response.addHeader(header.getKey(), value);
			}
		}
		// a client which waits for the answer to Expect has sent nothing, and reading would ask it to
		lingering = Lingering.announced(responseHeaders) && (bodyRequested || !headers.containsKey("Expect"));
		String type = responseHeaders.getFirst(HttpHeaders.CONTENT_TYPE);
		if (type != null && !hasCharset(type)) {
			// some containers would add a default which has nothing to do with the encoding of the body
			response.setCharacterEncoding((String) null);
		}
		if (length > 0) {
			response.setContentLengthLong(length);
		}
		if (lingering && length == 0) {
			// sent now, so that the client has the response before the rest of its request is dropped
			response.setContentLength(0);
		}
		if (length == NO_BODY || lingering && length == 0) {
			// a container announces the length 0 for a response which is complete before its headers are sent
			response.flushBuffer();
		}
		if (length == 0 || length == NO_BODY) {
			return OutputStream.nullOutputStream();
		}
		if (lingering && length > 0) {
			// the handler closes the body, which must not complete the response before the request is dropped
			unfinished = response.getOutputStream();
			return Lingering.unfinished(unfinished);
		}
		return response.getOutputStream();
	}

	private static boolean hasCharset(String contentType) {
		String parameter = "charset=";
		for (int i = contentType.indexOf(';'); i >= 0 && i <= contentType.length() - parameter.length(); i++) {
			if (contentType.regionMatches(true, i, parameter, 0, parameter.length())) {
				return true;
			}
		}
		return false;
	}

	@Override
	public void close() {
		if (!ended.compareAndSet(false, true)) {
			return;
		}
		if (lingering) {
			linger();
		}
		if (async != null) {
			async.complete();
		}
	}

	/**
	 * Drops what the client still sends of a request which was answered without reading it. A
	 * container closes the connection of such a request when the servlet returns, which resets it: the
	 * client would lose the response which it has not read yet. The servlet API cannot close only the
	 * output of a connection, and a container may do so itself when the response is complete and then
	 * take a pause of the client for the end of the request. So a response with a length is sent, but
	 * only completed after the rest was read. The end of one without a length cannot be sent without
	 * completing it, which the handler has done: the rest is read as long as the container delivers
	 * it. The time is limited by the container.
	 */
	private void linger() {
		try {
			Lingering.drain(request.getInputStream());
			if (unfinished != null) {
				unfinished.close();
			}
		} catch (IOException | RuntimeException e) {
			// the client is gone, or the container does not allow it at this point
		}
	}

	@Override
	public void abort() {
		if (!ended.compareAndSet(false, true)) {
			return;
		}
		aborted = true;
		if (async != null) {
			request.setAttribute(RestServlet.ABORT, true);
			async.dispatch();
		}
	}
}
