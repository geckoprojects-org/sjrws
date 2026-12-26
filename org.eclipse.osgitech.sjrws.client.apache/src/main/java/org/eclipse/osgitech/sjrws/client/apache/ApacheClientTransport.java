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

import java.util.concurrent.TimeUnit;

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
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.pool.PoolConcurrencyPolicy;
import org.apache.hc.core5.reactor.ssl.SSLBufferMode;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;
import org.osgi.service.component.annotations.Component;

/**
 * Uses the blocking HTTP client of Apache. It has no threads of its own, each request needs a virtual
 * one until its response has arrived.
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

		/** What a response means is decided by the application. */
		@Override
		public boolean retryRequest(HttpResponse response, int count, HttpContext context) {
			return false;
		}
	}

	@Override
	public String name() {
		return "apache";
	}

	@Override
	public Connector connect(ClientOptions options) {
		Timeout connectTimeout = Timeout.ofMilliseconds(options.connectTimeout().toMillis());
		PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder.create()
				.setTlsSocketStrategy(tls(options.tls()))
				.setConnectionFactory(CheckedConnection::create)
				.setPoolConcurrencyPolicy(PoolConcurrencyPolicy.LAX)
				// the others have no limit either, and event streams occupy connections for a long time
				.setMaxConnPerRoute(Integer.MAX_VALUE).setMaxConnTotal(Integer.MAX_VALUE)
				.setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(connectTimeout)
						.setSocketTimeout(Timeout.DISABLED).setValidateAfterInactivity(1, TimeUnit.SECONDS).build())
				.build();
		RequestConfig config = RequestConfig.custom().setResponseTimeout(Timeout.DISABLED)
				.setConnectionRequestTimeout(Timeout.DISABLED).setConnectionKeepAlive(KEEP_ALIVE)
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
		return new ApacheConnector(http, connections, options.readTimeout());
	}

	private static DefaultClientTlsStrategy tls(TlsOptions tls) {
		String[] ciphers = tls.cipherSuites().isEmpty() ? null : tls.cipherSuites().toArray(String[]::new);
		// the JDK checks the host name as part of the handshake
		return new DefaultClientTlsStrategy(tls.context(), tls.protocols().toArray(String[]::new), ciphers, SSLBufferMode.STATIC,
				HostnameVerificationPolicy.BUILTIN, null);
	}
}
