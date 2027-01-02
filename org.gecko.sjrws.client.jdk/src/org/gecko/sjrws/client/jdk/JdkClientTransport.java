/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.jdk;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.gecko.sjrws.client.transport.ClientOptions;
import org.gecko.sjrws.client.transport.ClientTransport;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.client.transport.TransportResponse;
import org.osgi.service.component.annotations.Component;

/**
 * Uses the HTTP client of the JDK. It needs no further library, supports HTTP/2, and is the default if
 * several transports are installed.
 */
@Component
public final class JdkClientTransport implements ClientTransport {

	private static final String NAME = "jdk";
	/** Bytes. An entity with a known length up to this is given to the HTTP client as a whole. */
	private static final int MAX_DIRECT = 64 * 1024;

	record JdkConnector(HttpClient http, ClientOptions options) implements Connector {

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
			if (request.body() == null) {
				withoutBody(builder, request.method());
			} else if (request.body() instanceof ByteArrayInputStream) {
				// it is in memory whatever its size, and reading it as a stream would copy it and need a thread
				try (InputStream body = request.body()) {
					byte[] content = body.readAllBytes();
					if (request.length() >= 0 && content.length != request.length()) {
						throw new IOException("The body does not have the length " + request.length() + ". The request was not sent");
					}
					builder.method(request.method(), content.length == 0 ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(content));
				}
			} else if (request.length() >= 0 && request.length() <= MAX_DIRECT) {
				// a small entity which is complete: without the buffer and the thread that a stream needs
				try (InputStream body = request.body()) {
					byte[] content = body.readNBytes((int) request.length());
					if (content.length < request.length() || body.read() >= 0) {
						throw new IOException("The body does not have the length " + request.length() + ". The request was not sent");
					}
					builder.method(request.method(), content.length == 0 ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(content));
				}
			} else {
				BodyPublisher body = BodyPublishers.ofInputStream(once(request.body()));
				builder.method(request.method(),
						request.length() < 0 ? body : BodyPublishers.fromPublisher(body, request.length()));
			}
			HttpResponse<InputStream> response;
			try {
				response = http.send(builder.build(), BodyHandlers.ofInputStream());
			} catch (IOException e) {
				// the entity may be read by this thread: its reader can notice the interrupt before the HTTP client
				if (Thread.interrupted() || interruptedWhileReading(e)) {
					InterruptedException interrupted = new InterruptedException("The request was interrupted");
					interrupted.initCause(e);
					throw interrupted;
				}
				throw e;
			}
			return new TransportResponse(response.statusCode(), response.headers().map(), response.body());
		}

		/** All other characters would arrive as question marks. */
		@Override
		public boolean sendsInHeader(char character) {
			return character < 0x80;
		}

		/** A timeout is an interrupted I/O as well, but nobody has interrupted the caller then. */
		private static boolean interruptedWhileReading(Throwable failure) {
			for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
				if (cause instanceof InterruptedIOException && !(cause instanceof SocketTimeoutException)) {
					return true;
				}
			}
			return false;
		}

		/** The HTTP client may repeat a request by itself. The entity was read then, and its rest must not be sent as a whole. */
		static Supplier<InputStream> once(InputStream body) {
			AtomicBoolean used = new AtomicBoolean();
			return () -> used.compareAndSet(false, true) ? body : new InputStream() {
				@Override
				public int read() throws IOException {
					throw new IOException("The request was not repeated, as its entity is a stream which was already read. Send it again");
				}
			};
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
