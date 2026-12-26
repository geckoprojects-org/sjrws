/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.eclipse.osgitech.sjrws.common.Usage;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;

/**
 * The connections and threads of a client. Several clients can share them, as an HTTP client needs a
 * thread and memory of its own. Everything is created on first use.
 */
public final class Connections implements AutoCloseable {

	private final ExecutorService executor;
	private final ClientOptions options;
	private final Usage usage = new Usage();
	private ExecutorService ownExecutor;
	private ClientTransport transport;
	private ClientTransport.Connector connector;
	private boolean closed;

	/**
	 * @param properties settings, see {@link ClientOptions}
	 * @throws IllegalArgumentException if a value is not valid
	 */
	public Connections(Map<String, Object> properties) {
		this(properties, null, null, null, null);
	}

	/** Values which are {@code null} are taken from the properties. */
	Connections(Map<String, Object> properties, TlsOptions tls, ExecutorService executor, Duration connectTimeout,
			Duration readTimeout) {
		this.executor = executor;
		this.options = ClientOptions.of(properties, connectTimeout, readTimeout, tls, task -> executor().execute(task));
	}

	ClientOptions options() {
		return options;
	}

	Usage usage() {
		return usage;
	}

	synchronized ClientTransport.Connector connector() {
		if (closed) {
			throw new IllegalStateException("The client is closed");
		}
		if (connector == null) {
			transport = Transports.use(options.properties(), this);
			try {
				connector = transport.connect(options);
			} catch (LinkageError e) {
				Transports.release(this);
				throw new IllegalStateException(
						"The client transport \"" + transport.name() + "\" cannot be started, a library is missing: " + e, e);
			}
		}
		return connector;
	}

	/** The next request uses another transport, if there is a suitable one. */
	synchronized void closeUnusable() {
		if (connector != null && !Transports.usable(transport)) {
			closeConnector();
		}
	}

	private void closeConnector() {
		Transports.release(this);
		transport = null;
		if (connector != null) {
			connector.close();
			connector = null;
		}
	}

	synchronized ExecutorService executor() {
		if (executor != null) {
			return executor;
		}
		if (ownExecutor == null) {
			ownExecutor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("sjrws-client-", 0).factory());
		}
		return ownExecutor;
	}

	/** Closes the connections as soon as the running requests have their response. */
	public void retire() {
		usage.retire(this::close);
	}

	/** Closes the connections immediately. An executor of the application is left alone. */
	@Override
	public synchronized void close() {
		closed = true;
		closeConnector();
		if (ownExecutor != null) {
			ownExecutor.shutdownNow();
		}
	}
}
