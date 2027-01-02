/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.jetty;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.channels.AsynchronousCloseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;

import org.eclipse.jetty.client.BytesRequestContent;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.HttpProxy;
import org.eclipse.jetty.client.InputStreamRequestContent;
import org.eclipse.jetty.client.InputStreamResponseListener;
import org.eclipse.jetty.client.ProxyAuthenticationProtocolHandler;
import org.eclipse.jetty.client.RedirectProtocolHandler;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.Response;
import org.eclipse.jetty.client.Result;
import org.eclipse.jetty.client.WWWAuthenticationProtocolHandler;
import org.eclipse.jetty.client.transport.HttpClientTransportOverHTTP;
import org.eclipse.jetty.http.HttpCookieStore;
import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.ClientConnector;
import org.eclipse.jetty.io.Connection;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.VirtualThreadPool;
import org.gecko.sjrws.client.transport.ClientOptions;
import org.gecko.sjrws.client.transport.ClientTransport;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.client.transport.TransportResponse;
import org.gecko.sjrws.spi.TlsOptions;
import org.osgi.service.component.annotations.Component;

/** Uses the HTTP client of Jetty with one selector. All threads except the one of its scheduler are virtual ones. */
@Component
public final class JettyClientTransport implements ClientTransport {

	/** Milliseconds, how long an unused connection stays open. */
	private static final int KEEP_ALIVE = 30_000;
	/** Milliseconds, how long closing a completely read body waits for the end of the request. */
	private static final int FINISH = 500;
	/**
	 * Milliseconds which a response gets to finish by itself if it is closed before its end was read. Often the
	 * end is on its way: then the connection can be used again, and the request is not terminated while Jetty
	 * reads that end in another thread.
	 */
	private static final int GRACE = 5;
	private static final int MAX_HEADER_SIZE = 64 * 1024;
	private static final Set<String> REPEATABLE = Set.of("GET", "HEAD", "OPTIONS", "PUT", "DELETE", "TRACE");

	private static final class Tls extends SslContextFactory.Client {

		private final TlsOptions tls;

		Tls(TlsOptions tls) {
			this.tls = tls;
			setSslContext(tls.context());
		}

		@Override
		public void customize(SSLEngine engine) {
			SSLParameters parameters = tls.clientParameters();
			parameters.setEndpointIdentificationAlgorithm("HTTPS");
			engine.setSSLParameters(parameters);
		}
	}

	/** Jetty would otherwise start another thread in advance for each event. */
	private static final class Threads extends VirtualThreadPool {
		@Override
		public boolean tryExecute(Runnable task) {
			return false;
		}
	}

	/** The body of a request with its length. */
	private static final class Upload extends InputStreamRequestContent {

		private final long length;

		Upload(InputStream body, long length) {
			super(null, body, null);
			this.length = length;
		}

		@Override
		public long getLength() {
			return length;
		}
	}

	/**
	 * Terminates the request if the body is closed and the response does not finish. It waits for that, because Jetty
	 * finishes a response in another thread: long after the end was read, shortly before it. Terminating a response
	 * which is about to finish would close a connection that can be used again.
	 */
	private static final class Body extends FilterInputStream {

		private final Request request;
		private final Responses listener;
		private boolean ended;

		Body(Responses listener, Request request, boolean empty) {
			super(listener.getInputStream());
			this.listener = listener;
			this.request = request;
			this.ended = empty;
		}

		@Override
		public int read() throws IOException {
			int result = checked(super::read);
			if (result >= 0) {
				listener.arrived.decrementAndGet();
			}
			ended |= result < 0;
			return result;
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			if (length == 0) {
				// Jetty would wait for the next piece, readNBytes asks like this after its last byte
				return 0;
			}
			int result = checked(() -> super.read(bytes, offset, length));
			if (result > 0) {
				listener.arrived.addAndGet(-result);
			}
			ended |= result < 0;
			return result;
		}

		private interface Read {

			int run() throws IOException;
		}

		/** If assertions are enabled, Jetty fails with an error when a response exceeds its limits. */
		private static int checked(Read read) throws IOException {
			try {
				return read.run();
			} catch (AssertionError e) {
				throw new IOException("The response is not valid", e);
			}
		}

		@Override
		public long skip(long count) throws IOException {
			long result = super.skip(count);
			listener.arrived.addAndGet(-result);
			return result;
		}

		/** The stream of Jetty always says 0. */
		@Override
		public int available() {
			return (int) Math.min(Integer.MAX_VALUE, listener.arrived.get());
		}

		@Override
		public void close() throws IOException {
			if (!finished(ended ? FINISH : GRACE)) {
				request.abort(new AsynchronousCloseException());
			}
			super.close();
		}

		/** The time only runs out if the server has answered without reading the whole request. */
		private boolean finished(int millis) {
			try {
				listener.await(millis, TimeUnit.MILLISECONDS);
				return true;
			} catch (TimeoutException e) {
				return false;
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	/**
	 * A response which is complete counts, also if the request could not be sent completely after it: a
	 * server which does not want the body answers and closes the connection, which fails the upload.
	 * Jetty would report that failure instead of the response.
	 */
	private static final class Responses extends InputStreamResponseListener {

		/** Bytes of the entity which have arrived and were not read yet. */
		private final AtomicLong arrived = new AtomicLong();
		private volatile boolean answered;

		@Override
		public void onBegin(Response response) {
			answered = true;
			super.onBegin(response);
		}

		@Override
		public void onContent(Response response, Content.Chunk chunk, Runnable demander) {
			// before the reader can see them
			arrived.addAndGet(chunk.remaining());
			super.onContent(response, chunk, demander);
		}

		@Override
		public void onComplete(Result result) {
			boolean complete = result.getResponseFailure() == null && result.getRequestFailure() != null;
			super.onComplete(complete ? new Result(result.getRequest(), result.getResponse()) : result);
		}
	}

	private record JettyConnector(HttpClient http, ClientOptions options) implements Connector {

		@Override
		public TransportResponse send(TransportRequest given) throws IOException, InterruptedException {
			long timeout = options.readTimeout().isZero() ? Long.MAX_VALUE : TimeUnit.MILLISECONDS.toNanos(options.readTimeout().toMillis());
			return send(given, System.nanoTime() + timeout);
		}

		/** @param end of the time for the response, a value of {@link System#nanoTime()} */
		private TransportResponse send(TransportRequest given, long end) throws IOException, InterruptedException {
			Request request = http.newRequest(given.uri()).method(given.method()).idleTimeout(0, TimeUnit.MILLISECONDS);
			request.headers(h -> given.headers().forEach((name, values) -> values.forEach(v -> h.add(name, v))));
			if (given.body() instanceof ByteArrayInputStream memory) {
				// without the pieces of 4 KB which a stream is read in, each of them a task
				byte[] content = memory.readAllBytes();
				memory.close();
				if (given.length() >= 0 && content.length != given.length()) {
					throw new IOException("The body does not have the length " + given.length() + ". The request was not sent");
				}
				request.body(new BytesRequestContent((String) null, content));
			} else if (given.body() != null) {
				request.body(new Upload(given.body(), given.length()));
			}
			Responses listener = new Responses();
			request.send(listener);
			try {
				Response response = listener.get(end - System.nanoTime(), TimeUnit.NANOSECONDS);
				return new TransportResponse(response.getStatus(), headers(response), new Body(listener, request, isEmpty(given, response)));
			} catch (ExecutionException e) {
				if (http.isRunning() && isRepeatable(given, request, listener)) {
					// the connection is gone, so this ends at the latest with a new one
					return send(given, end);
				}
				close(given);
				throw e.getCause() instanceof SocketTimeoutException ? timeout(e.getCause()) : new IOException(e.getCause());
			} catch (TimeoutException e) {
				request.abort(e);
				close(given);
				throw timeout(e);
			} catch (InterruptedException e) {
				request.abort(e);
				close(given);
				throw e;
			}
		}

		/** The server may have closed a connection which was not used just before the request arrived. */
		private static boolean isRepeatable(TransportRequest given, Request request, Responses listener) {
			return given.body() == null && !listener.answered && REPEATABLE.contains(given.method())
					&& request.getConnection() instanceof Connection used && used.getMessagesIn() > 0;
		}

		private static boolean isEmpty(TransportRequest given, Response response) {
			return "HEAD".equals(given.method()) || response.getStatus() == 204 || response.getStatus() == 304
					|| response.getHeaders().getLongField(HttpHeader.CONTENT_LENGTH) == 0;
		}

		private static void close(TransportRequest given) throws IOException {
			if (given.body() != null) {
				given.body().close();
			}
		}

		private static SocketTimeoutException timeout(Throwable cause) {
			SocketTimeoutException result = new SocketTimeoutException("Timeout while waiting for the response");
			result.initCause(cause);
			return result;
		}

		private static Map<String, List<String>> headers(Response response) {
			Map<String, List<String>> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
			for (HttpField field : response.getHeaders()) {
				result.computeIfAbsent(field.getName(), n -> new ArrayList<>(1)).add(field.getValue());
			}
			return result;
		}

		@Override
		public void close() {
			try {
				http.stop();
			} catch (Exception e) {
				throw new IllegalStateException("The client could not be stopped", e);
			}
		}
	}

	@Override
	public String name() {
		return "jetty";
	}

	@Override
	public Connector connect(ClientOptions options) {
		ClientConnector connector = new ClientConnector();
		connector.setSelectors(1);
		connector.setSslContextFactory(new Tls(options.tls()));
		HttpClient http = new HttpClient(new HttpClientTransportOverHTTP(connector));
		VirtualThreadPool threads = new Threads();
		threads.setName("sjrws-client-jetty");
		http.setExecutor(threads);
		http.setName("sjrws-client-jetty");
		http.setConnectTimeout(options.connectTimeout().toMillis());
		http.setIdleTimeout(KEEP_ALIVE);
		// without it every server which was ever called stays in memory
		http.setDestinationIdleTimeout(KEEP_ALIVE);
		// the others have no limit either, and event streams occupy connections for a long time
		http.setMaxConnectionsPerDestination(Short.MAX_VALUE);
		http.setMaxRequestsQueuedPerDestination(Integer.MAX_VALUE);
		http.setMaxResponseHeadersSize(MAX_HEADER_SIZE);
		http.setMaxRequestHeadersSize(MAX_HEADER_SIZE);
		http.setFollowRedirects(false);
		http.setHttpCookieStore(new HttpCookieStore.Empty());
		http.setUserAgentField(null);
		if (options.proxy() != null) {
			http.getProxyConfiguration().addProxy(new HttpProxy(options.proxy().getHostString(), options.proxy().getPort()));
		}
		try {
			http.start();
		} catch (Exception e) {
			throw new IllegalStateException("The client could not be started", e);
		}
		http.getContentDecoderFactories().clear();
		for (String handler : List.of(RedirectProtocolHandler.NAME, WWWAuthenticationProtocolHandler.NAME,
				ProxyAuthenticationProtocolHandler.NAME)) {
			http.getProtocolHandlers().remove(handler);
		}
		return new JettyConnector(http, options);
	}
}
