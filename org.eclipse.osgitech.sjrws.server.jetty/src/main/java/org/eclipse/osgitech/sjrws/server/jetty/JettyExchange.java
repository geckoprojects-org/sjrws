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

import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.io.EofException;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;

import jakarta.ws.rs.core.MultivaluedMap;

final class JettyExchange implements Exchange {

	private final Request request;
	private final Response response;
	private final Callback callback;
	private final Headers<String> headers = new Headers<>();
	private OutputStream out;

	JettyExchange(Request request, Response response, Callback callback) {
		this.request = request;
		this.response = response;
		this.callback = callback;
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

	@Override
	public InputStream body() {
		return Content.Source.asInputStream(request);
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
	public <T> T unwrap(Class<T> type) {
		return type.isInstance(request) ? type.cast(request) : type.isInstance(response) ? type.cast(response) : null;
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> responseHeaders, long length) throws IOException {
		response.setStatus(status);
		responseHeaders.forEach((name, values) -> values.forEach(v -> response.getHeaders().add(name, v)));
		if (length > 0) {
			response.getHeaders().put(HttpHeader.CONTENT_LENGTH, length);
		}
		out = length == 0 ? OutputStream.nullOutputStream() : Response.asBufferedOutputStream(request, response);
		return out;
	}

	@Override
	public void close() {
		try {
			if (out != null) {
				out.close();
			}
			callback.succeeded();
		} catch (IOException e) {
			callback.failed(e);
		}
	}

	@Override
	public void abort() {
		callback.failed(new EofException("The response is not complete"));
	}
}
