/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.apache;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.routing.RoutingSupport;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.apache.hc.core5.io.CloseMode;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport.Connector;
import org.eclipse.osgitech.sjrws.client.transport.TransportRequest;
import org.eclipse.osgitech.sjrws.client.transport.TransportResponse;

/** Sends the requests of a client. */
final class ApacheConnector implements Connector {

	/** Returns the connection at the end of the body, and terminates it if it is closed before. */
	private static final class Body extends FilterInputStream {

		private final HttpUriRequestBase request;
		private final ClassicHttpResponse response;
		private volatile boolean complete;

		Body(InputStream in, HttpUriRequestBase request, ClassicHttpResponse response) {
			super(in);
			this.request = request;
			this.response = response;
		}

		private int complete(int n) {
			complete |= n < 0;
			return n;
		}

		@Override
		public int read() throws IOException {
			return complete(super.read());
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			return complete(super.read(buffer, offset, length));
		}

		@Override
		public void close() throws IOException {
			if (complete) {
				response.close();
			} else {
				// a normal close would wait for the rest of the body
				abort(request, response);
			}
		}
	}

	private final CloseableHttpClient http;
	private final PoolingHttpClientConnectionManager connections;
	private final Duration readTimeout;
	private final AtomicLong nextCleanup = new AtomicLong(System.nanoTime());

	ApacheConnector(CloseableHttpClient http, PoolingHttpClientConnectionManager connections, Duration readTimeout) {
		this.http = http;
		this.connections = connections;
		this.readTimeout = readTimeout;
	}

	/** An own thread is needed, because only the caller can be interrupted while a socket is used. */
	@Override
	public TransportResponse send(TransportRequest given) throws IOException, InterruptedException {
		closeIdle();
		HttpUriRequestBase request = new HttpUriRequestBase(given.method(), given.uri());
		given.headers().forEach((name, values) -> values.forEach(v -> request.addHeader(name, v)));
		if (given.body() != null) {
			request.setEntity(new InputStreamEntity(new CheckedConnection.Source(given.body()), given.length(), null));
		}
		CompletableFuture<ClassicHttpResponse> result = new CompletableFuture<>();
		Thread.ofVirtual().name("sjrws-client-apache").start(() -> execute(request, given.body(), result));
		try {
			ClassicHttpResponse response = readTimeout.isZero() ? result.get()
					: result.get(readTimeout.toNanos(), TimeUnit.NANOSECONDS);
			return convert(request, response);
		} catch (ExecutionException e) {
			throw e.getCause() instanceof SocketTimeoutException ? timeout(e.getCause()) : new IOException(e.getCause());
		} catch (TimeoutException e) {
			cancel(request, result, e);
			throw timeout(null);
		} catch (InterruptedException e) {
			cancel(request, result, e);
			throw e;
		}
	}

	private static SocketTimeoutException timeout(Throwable cause) {
		SocketTimeoutException result = new SocketTimeoutException("Timeout while waiting for the response");
		result.initCause(cause);
		return result;
	}

	private static void cancel(HttpUriRequestBase request, CompletableFuture<ClassicHttpResponse> result, Exception reason) {
		// if this comes too late, the response has to be released
		result.completeExceptionally(reason);
		request.cancel();
	}

	private void execute(HttpUriRequestBase request, InputStream body, CompletableFuture<ClassicHttpResponse> result) {
		try (body) {
			ClassicHttpResponse response = http.executeOpen(RoutingSupport.determineHost(request), request, null);
			if (!result.complete(response)) {
				abort(request, response);
			}
		} catch (CheckedConnection.Source.Failure e) {
			result.completeExceptionally(e.getCause());
		} catch (IOException | HttpException | RuntimeException | LinkageError e) {
			result.completeExceptionally(e);
		}
	}

	private static void abort(HttpUriRequestBase request, ClassicHttpResponse response) {
		request.cancel();
		try {
			response.close();
		} catch (IOException e) {
			// the connection is already closed
		}
	}

	private static TransportResponse convert(HttpUriRequestBase request, ClassicHttpResponse response) throws IOException {
		Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		for (Header header : response.getHeaders()) {
			headers.computeIfAbsent(header.getName(), n -> new ArrayList<>(1)).add(header.getValue());
		}
		InputStream content = response.getEntity() == null ? null : response.getEntity().getContent();
		if (content == null) {
			response.close();
		}
		return new TransportResponse(response.getCode(), headers,
				content == null ? InputStream.nullInputStream() : new Body(content, request, response));
	}

	/** Without a thread that does it, so unused connections are closed by the next request to any server. */
	private void closeIdle() {
		long now = System.nanoTime();
		long due = nextCleanup.get();
		if (now - due >= 0 && nextCleanup.compareAndSet(due, now + ApacheClientTransport.KEEP_ALIVE.toNanoseconds())) {
			connections.closeIdle(ApacheClientTransport.KEEP_ALIVE);
		}
	}

	@Override
	public void close() {
		http.close(CloseMode.IMMEDIATE);
	}
}
