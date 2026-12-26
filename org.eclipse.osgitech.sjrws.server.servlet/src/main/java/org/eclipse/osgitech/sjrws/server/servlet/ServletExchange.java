/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.servlet;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.Principal;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSession;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;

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

	ServletExchange(HttpServletRequest request, HttpServletResponse response) {
		this.request = request;
		this.response = response;
		for (String name : Collections.list(request.getHeaderNames())) {
			headers.addAll(name, Collections.list(request.getHeaders(name)));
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
				// the normal end
			}

			@Override
			public void onTimeout(AsyncEvent event) {
				// there is none, see suspend()
			}

			@Override
			public void onStartAsync(AsyncEvent event) {
				// only this exchange starts it
			}
		});
		return false;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		response.setStatus(status);
		responseHeaders.forEach((name, values) -> values.forEach(v -> response.addHeader(name, v)));
		String type = responseHeaders.getFirst(HttpHeaders.CONTENT_TYPE);
		if (type != null && !type.toLowerCase(Locale.ROOT).contains("charset=")) {
			// some containers would add a default which has nothing to do with the encoding of the body
			response.setCharacterEncoding((String) null);
		}
		if (length > 0) {
			response.setContentLengthLong(length);
		}
		if (length == NO_BODY) {
			// a container announces the length 0 for a response which is complete before its headers are sent
			response.flushBuffer();
		}
		return length == 0 || length == NO_BODY ? OutputStream.nullOutputStream() : response.getOutputStream();
	}

	@Override
	public void close() {
		if (ended.compareAndSet(false, true) && async != null) {
			async.complete();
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
