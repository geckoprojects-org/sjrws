/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.apache;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.channels.SocketChannel;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.pool.PoolConcurrencyPolicy;
import org.apache.hc.core5.reactor.ssl.SSLBufferMode;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.gecko.sjrws.client.transport.ClientOptions;
import org.gecko.sjrws.client.transport.ClientTransport;
import org.gecko.sjrws.spi.TlsOptions;
import org.osgi.service.component.annotations.Component;

/**
 * Uses the blocking HTTP client of Apache. It has no threads of its own: the thread of the caller sends
 * the request and reads the response.
 */
@Component
public final class ApacheClientTransport implements ClientTransport {

	/** How long an unused connection stays open. */
	static final TimeValue KEEP_ALIVE = TimeValue.ofSeconds(30);

	/** Repeats a request once if the server closed the connection while it was idle. */
	private static final class Retry extends DefaultHttpRequestRetryStrategy {

		Retry() {
			super(1, TimeValue.ZERO_MILLISECONDS);
		}

		/** An interrupt closes the connection like a failure does, but the caller does not want an answer any more. */
		@Override
		public boolean retryRequest(HttpRequest request, IOException failure, int count, HttpContext context) {
			return !Thread.currentThread().isInterrupted() && super.retryRequest(request, failure, count, context);
		}

		/** What a response means is decided by the application. */
		@Override
		public boolean retryRequest(HttpResponse response, int count, HttpContext context) {
			return false;
		}
	}

	/**
	 * Looks up the addresses of a server with a thread of its own, as that cannot be interrupted and has
	 * no time limit. Only a new connection needs it. The caller waits and can be interrupted, and the
	 * read timeout ends the wait.
	 */
	private static final class Resolver implements DnsResolver {

		@Override
		public InetAddress[] resolve(String host) throws UnknownHostException {
			if (!ApacheConnector.CALL.isBound()) {
				return SystemDefaultDnsResolver.INSTANCE.resolve(host);
			}
			CompletableFuture<InetAddress[]> result = new CompletableFuture<>();
			Thread.ofVirtual().name("sjrws-client-apache-lookup").start(() -> {
				try {
					result.complete(SystemDefaultDnsResolver.INSTANCE.resolve(host));
				} catch (UnknownHostException | RuntimeException e) {
					result.completeExceptionally(e);
				}
			});
			ApacheConnector.CALL.get().lookup(result);
			try {
				return result.get();
			} catch (ExecutionException e) {
				if (e.getCause() instanceof UnknownHostException unknown) {
					throw unknown;
				}
				throw failed(e.getCause());
			} catch (CancellationException e) {
				throw failed(e);
			} catch (InterruptedException e) {
				// the request ends with this, and the caller finds out why
				Thread.currentThread().interrupt();
				throw failed(e);
			}
		}

		private static UnknownHostException failed(Throwable cause) {
			UnknownHostException result = new UnknownHostException("The lookup of the host name did not finish");
			result.initCause(cause);
			return result;
		}

		@Override
		public String resolveCanonicalHostname(String host) throws UnknownHostException {
			return SystemDefaultDnsResolver.INSTANCE.resolveCanonicalHostname(host);
		}
	}

	/**
	 * A socket with a channel: a thread which waits for it can be interrupted, which closes the socket.
	 * A plain socket only does that for virtual threads.
	 */
	private static Socket socket(Proxy proxy) throws IOException {
		if (proxy != null && proxy.type() != Proxy.Type.DIRECT) {
			throw new IOException("A SOCKS proxy is not supported, so no connection was opened. Use an HTTP proxy, see the setting "
					+ ClientOptions.PROXY);
		}
		return SocketChannel.open().socket();
	}

	@Override
	public String name() {
		return "apache";
	}

	@Override
	public Connector connect(ClientOptions options) {
		return connect(options, KEEP_ALIVE);
	}

	ApacheConnector connect(ClientOptions options, TimeValue keepAlive) {
		Timeout connectTimeout = Timeout.ofMilliseconds(options.connectTimeout().toMillis());
		PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder.create()
				.setTlsSocketStrategy(tls(options.tls()))
				.setDetachedSocketFactory(ApacheClientTransport::socket).setDnsResolver(new Resolver())
				.setConnectionFactory(CheckedConnection::create)
				.setPoolConcurrencyPolicy(PoolConcurrencyPolicy.LAX)
				// the others have no limit either, and event streams occupy connections for a long time
				.setMaxConnPerRoute(Integer.MAX_VALUE).setMaxConnTotal(Integer.MAX_VALUE)
				.setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(connectTimeout)
						.setSocketTimeout(Timeout.DISABLED).setValidateAfterInactivity(1, TimeUnit.SECONDS).build())
				.build();
		RequestConfig config = RequestConfig.custom().setResponseTimeout(Timeout.DISABLED)
				.setConnectionRequestTimeout(Timeout.DISABLED).setConnectionKeepAlive(keepAlive)
				.setProtocolUpgradeEnabled(false).setRedirectsEnabled(false).build();
		HttpClientBuilder builder = HttpClientBuilder.create().setConnectionManager(connections)
				.setDefaultRequestConfig(config).setRetryStrategy(new Retry()).disableCookieManagement()
				.disableRedirectHandling().disableContentCompression().disableAuthCaching().disableConnectionState();
		if (options.proxy() == null) {
			// without a setting, the system properties of the JVM would be used
			builder.setRoutePlanner(new DefaultRoutePlanner(null));
		} else {
			builder.setProxy(new HttpHost(options.proxy().getHostString(), options.proxy().getPort()));
		}
		CloseableHttpClient http = builder.build();
		return new ApacheConnector(http, connections, options.readTimeout(), keepAlive);
	}

	private static DefaultClientTlsStrategy tls(TlsOptions tls) {
		String[] ciphers = tls.cipherSuites().isEmpty() ? null : tls.cipherSuites().toArray(String[]::new);
		// the JDK checks the host name as part of the handshake
		return new DefaultClientTlsStrategy(tls.context(), tls.protocols().toArray(String[]::new), ciphers, SSLBufferMode.STATIC,
				HostnameVerificationPolicy.BUILTIN, null);
	}
}
