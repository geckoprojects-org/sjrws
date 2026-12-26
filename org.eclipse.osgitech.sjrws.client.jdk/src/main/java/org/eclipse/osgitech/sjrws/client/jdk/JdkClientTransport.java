/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.jdk;

import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.eclipse.osgitech.sjrws.client.transport.TransportRequest;
import org.eclipse.osgitech.sjrws.client.transport.TransportResponse;
import org.osgi.service.component.annotations.Component;

/**
 * Uses the HTTP client of the JDK. It needs no further library, supports HTTP/2, and is the default if
 * several transports are installed.
 */
@Component
public final class JdkClientTransport implements ClientTransport {

	private static final String NAME = "jdk";

	private record JdkConnector(HttpClient http, ClientOptions options) implements Connector {

		@Override
		public TransportResponse send(TransportRequest request) throws IOException, InterruptedException {
			boolean https = "https".equalsIgnoreCase(request.uri().getScheme());
			// upgrading to HTTP/2 without TLS costs a round trip and is rarely supported
			HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
					.version(https ? HttpClient.Version.HTTP_2 : HttpClient.Version.HTTP_1_1);
			if (!options.readTimeout().isZero()) {
				builder.timeout(options.readTimeout());
			}
			request.headers().forEach((name, values) -> values.forEach(v -> builder.header(name, v)));
			if (request.body() != null && request.length() == 0) {
				request.body().close();
			}
			if (request.body() == null) {
				withoutBody(builder, request.method());
			} else {
				BodyPublisher body = BodyPublishers.ofInputStream(request::body);
				builder.method(request.method(), request.length() < 0 ? body
						: request.length() == 0 ? BodyPublishers.noBody() : BodyPublishers.fromPublisher(body, request.length()));
			}
			HttpResponse<InputStream> response = http.send(builder.build(), BodyHandlers.ofInputStream());
			return new TransportResponse(response.statusCode(), response.headers().map(), response.body());
		}

		/** The generic method would send Content-Length: 0 for all of them. */
		private static void withoutBody(HttpRequest.Builder builder, String method) {
			switch (method) {
			case "GET" -> builder.GET();
			case "DELETE" -> builder.DELETE();
			case "HEAD" -> builder.HEAD();
			default -> builder.method(method, BodyPublishers.noBody());
			}
		}

		@Override
		public void close() {
			http.shutdownNow();
		}
	}

	@Override
	public String name() {
		return NAME;
	}

	@Override
	public Connector connect(ClientOptions options) {
		HttpClient.Builder builder = HttpClient.newBuilder().executor(options.executor())
				.followRedirects(HttpClient.Redirect.NEVER).sslContext(options.tls().context())
				.sslParameters(options.tls().clientParameters());
		if (!options.connectTimeout().isZero()) {
			builder.connectTimeout(options.connectTimeout());
		}
		// without a setting, the system properties of the JVM would be used
		builder.proxy(options.proxy() == null ? HttpClient.Builder.NO_PROXY : ProxySelector.of(options.proxy()));
		return new JdkConnector(builder.build(), options);
	}
}
