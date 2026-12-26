/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.jdk;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.security.Principal;
import java.util.concurrent.CountDownLatch;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsExchange;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.SecurityContext;

final class JdkExchange implements Exchange {

	private final HttpExchange exchange;
	private final Headers<String> headers;
	private final CountDownLatch ended = new CountDownLatch(1);
	private volatile boolean broken;

	JdkExchange(HttpExchange exchange) {
		this.exchange = exchange;
		this.headers = Headers.copyOf(exchange.getRequestHeaders());
	}

	@Override
	public String method() {
		return exchange.getRequestMethod();
	}

	@Override
	public String rawPath() {
		return exchange.getRequestURI().getRawPath();
	}

	@Override
	public String rawQuery() {
		return exchange.getRequestURI().getRawQuery();
	}

	@Override
	public MultivaluedMap<String, String> headers() {
		return headers;
	}

	@Override
	public InputStream body() {
		return exchange.getRequestBody();
	}

	@Override
	public boolean secure() {
		return exchange instanceof HttpsExchange;
	}

	@Override
	public String localAuthority() {
		InetSocketAddress address = exchange.getLocalAddress();
		String host = address.getAddress().getHostAddress();
		int scope = host.indexOf('%');
		host = scope < 0 ? host : host.substring(0, scope);
		return (host.indexOf(':') < 0 ? host : '[' + host + ']') + ':' + address.getPort();
	}

	@Override
	public SecurityContext securityContext() {
		return exchange.getPrincipal() == null ? null : new User(exchange.getPrincipal(), secure());
	}

	/** A user who was authenticated by the authenticator of the server. */
	private record User(Principal getUserPrincipal, boolean isSecure) implements SecurityContext {

		@Override
		public boolean isUserInRole(String role) {
			return false;
		}

		@Override
		public String getAuthenticationScheme() {
			return BASIC_AUTH;
		}
	}

	@Override
	public <T> T unwrap(Class<T> type) {
		return type.isInstance(exchange) ? type.cast(exchange) : null;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		responseHeaders.forEach((name, values) -> values.forEach(v -> exchange.getResponseHeaders().add(name, v)));
		// the server closes the connection if one of the streams was never requested
		exchange.getRequestBody();
		// 0 means chunked here, and -1 no content
		exchange.sendResponseHeaders(status, length == 0 ? -1 : length < 0 ? 0 : length);
		OutputStream body = exchange.getResponseBody();
		return length == 0 ? OutputStream.nullOutputStream() : body;
	}

	@Override
	public void close() {
		try {
			exchange.getRequestBody().close();
			exchange.getResponseBody().close();
			end(false);
		} catch (IOException e) {
			end(true);
		}
	}

	@Override
	public void abort() {
		end(true);
	}

	private void end(boolean incomplete) {
		broken = incomplete;
		ended.countDown();
	}

	/**
	 * Waits for the end of the response, which another thread may send.
	 *
	 * @throws IOException if it is not complete. Only an exception of the handler makes the server
	 *                     forget the connection. {@link HttpExchange#close()} would just close the
	 *                     socket, and after some of them the server accepts no connection any more
	 */
	void awaitEnd() throws IOException {
		try {
			ended.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException();
		}
		if (broken) {
			throw new IOException("The response is not complete");
		}
	}
}
