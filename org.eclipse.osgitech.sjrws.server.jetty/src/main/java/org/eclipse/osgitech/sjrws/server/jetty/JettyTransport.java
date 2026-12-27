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
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.channels.SelectableChannel;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.SSLEngine;

import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.io.EofException;
import org.eclipse.jetty.io.SelectorManager;
import org.eclipse.jetty.server.ConnectionFactory;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.NetworkConnectionLimit;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.server.handler.ErrorHandler;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.VirtualThreadPool;
import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.server.transport.Watchdog;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;

import org.osgi.service.component.annotations.Component;

/** Uses Jetty without its servlet layer. All threads are virtual ones. */
@Component
public final class JettyTransport implements ServerTransport {

	private static final Logger LOG = System.getLogger(JettyTransport.class.getName());

	/** Jetty allocates it for each response. */
	private static final int OUTPUT_BUFFER_SIZE = 4 * 1024;

	private static final class Requests extends Handler.Abstract {

		private final RequestHandler requests;

		Requests(RequestHandler requests) {
			this.requests = requests;
		}

		@Override
		public boolean handle(Request request, Response response, Callback callback) {
			Deadline deadline = Deadline.of(request.getConnectionMetaData());
			if (deadline != null) {
				deadline.requestStarted();
			}
			requests.handle(new JettyExchange(request, response, callback, deadline));
			return true;
		}
	}

	private static final class Tls extends SslContextFactory.Server {

		private final TlsOptions tls;

		Tls(TlsOptions tls) {
			this.tls = tls;
			setSslContext(tls.context());
		}

		@Override
		public void customize(SSLEngine engine) {
			engine.setSSLParameters(tls.serverParameters());
		}
	}

	private record JettyConnector(Server server, ServerConnector connector, RequestLimiter limiter, Watchdog watchdog,
			Accepted accepted)
			implements Connector {

		@Override
		public int port() {
			return connector.getLocalPort();
		}

		@Override
		public void stop(int graceSeconds) {
			connector.close();
			limiter.awaitIdle(graceSeconds);
			try {
				server.stop();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (Exception e) {
				throw new IllegalStateException("The server could not be stopped", e);
			} finally {
				watchdog.close();
				accepted.closeAll();
			}
		}
	}

	/**
	 * The connections which Jetty has accepted and not closed. One which is accepted while the selector of
	 * Jetty stops is not known to that selector: nothing would ever read or close it, and its client would wait
	 * for an answer until its own timeout. So they are closed when the server has stopped.
	 */
	private static final class Accepted implements SelectorManager.AcceptListener {

		private final Set<SelectableChannel> open = ConcurrentHashMap.newKeySet();
		private volatile boolean stopped;

		@Override
		public void onAccepting(SelectableChannel channel) {
			open.add(channel);
			if (stopped) {
				// accepted by a thread which did not notice the stop yet
				closeAll();
			}
		}

		@Override
		public void onAcceptFailed(SelectableChannel channel, Throwable cause) {
			open.remove(channel);
		}

		@Override
		public void onClosed(SelectableChannel channel) {
			open.remove(channel);
		}

		void closeAll() {
			stopped = true;
			for (SelectableChannel channel : open) {
				try {
					channel.close();
				} catch (IOException e) {
					LOG.log(Level.DEBUG, "A connection could not be closed", e);
				}
				open.remove(channel);
			}
		}
	}

	/**
	 * One thread for each request. Jetty would otherwise start another thread in advance for each
	 * request, to wait for the next one. Virtual threads are not preempted, so with one processor and
	 * a high load they would never run, and pile up without a limit.
	 */
	private static final class RequestThreads extends VirtualThreadPool {
		@Override
		public boolean tryExecute(Runnable task) {
			return false;
		}
	}

	@Override
	public Connector start(RequestHandler requests, ServerOptions options) throws IOException {
		VirtualThreadPool threads = new RequestThreads();
		threads.setName("sjrws-jetty");
		Server server = new Server(threads);
		ServerConnector connector = new ServerConnector(server, null, null, null, 0, 1, factories(options));
		connector.setHost(options.host());
		connector.setPort(options.port());
		connector.setIdleTimeout(options.idleTimeout() * 1000L);
		server.addConnector(connector);
		Accepted accepted = new Accepted();
		connector.getSelectorManager().addEventListener(accepted);
		Watchdog watchdog = new Watchdog(Math.min(options.requestTimeout(), options.idleTimeout()));
		connector.addBean(new Deadline.Factory(watchdog, options));
		server.addBean(new NetworkConnectionLimit(options.maxConnections(), server));
		RequestLimiter limiter = new RequestLimiter(requests, options);
		server.setHandler(new Requests(limiter));
		// the pages of Jetty would disclose details
		server.setErrorHandler((request, response, callback) -> {
			if (request.getAttribute(ErrorHandler.ERROR_EXCEPTION) instanceof EofException closed) {
				// Jetty closes the connection of a request which was not processed, as when the server stops.
				// An answer would tell the client that the application has failed
				callback.failed(closed);
			} else {
				callback.succeeded();
			}
			return true;
		});
		try {
			server.start();
		} catch (Exception e) {
			try {
				server.stop();
			} catch (Exception s) {
				e.addSuppressed(s);
			}
			watchdog.close();
			throw e instanceof IOException io ? io : new IOException(e);
		}
		return new JettyConnector(server, connector, limiter, watchdog, accepted);
	}

	private static ConnectionFactory[] factories(ServerOptions options) {
		HttpConfiguration configuration = new HttpConfiguration();
		configuration.setSendServerVersion(false);
		configuration.setSendDateHeader(true);
		configuration.setRequestHeaderSize(options.maxHeaderSize());
		configuration.setOutputBufferSize(OUTPUT_BUFFER_SIZE);
		configuration.setOutputAggregationSize(OUTPUT_BUFFER_SIZE);
		// 94 KB for each connection with the default of 1024
		configuration.setHeaderCacheSize(0);
		// the router checks and normalizes the path itself
		configuration.setUriCompliance(UriCompliance.UNSAFE);
		HttpConnectionFactory http = new HttpConnectionFactory(configuration);
		if (options.tls() == null) {
			return new ConnectionFactory[] { http };
		}
		// the name of the certificate is a matter of the client
		configuration.addCustomizer(new SecureRequestCustomizer(false));
		return new ConnectionFactory[] { new SslConnectionFactory(new Tls(options.tls()), http.getProtocol()), http };
	}

	@Override
	public <T> T createEndpoint(RequestHandler requests, ServerOptions options, Class<T> type) {
		return type == Handler.class ? type.cast(new Requests(new RequestLimiter(requests, options))) : null;
	}
}
