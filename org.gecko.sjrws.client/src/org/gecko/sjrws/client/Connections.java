/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.client.transport.ClientOptions;
import org.gecko.sjrws.client.transport.ClientTransport;
import org.gecko.sjrws.common.Usage;
import org.gecko.sjrws.spi.Settings;
import org.gecko.sjrws.spi.TlsOptions;

/**
 * The connections and threads of a client. Several clients can share them, as an HTTP client needs a
 * thread and memory of its own. Everything is created on first use.
 */
public final class Connections implements AutoCloseable {

	/** Enough for usual documents, and little enough for many responses at a time on a small device. */
	private static final long DEFAULT_MAX_ENTITY_SIZE = 8 * 1024 * 1024;
	/** Bytes per second: far below every real connection, far above a server which only keeps the call open. */
	private static final long DEFAULT_MIN_DATA_RATE = 256;

	private final ExecutorService executor;
	private final ClientOptions options;
	private final Duration totalTimeout;
	private final boolean limitedByTotal;
	private final long minDataRate;
	private final int maxEntitySize;
	private final Timeouts timeouts;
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
		// the transport and the client itself never use the executor of the application: it can have a single thread
		ClientOptions given = ClientOptions.of(properties, connectTimeout, readTimeout, tls, task -> internal().execute(task));
		Settings settings = new Settings(properties, "sjrws.client.");
		this.totalTimeout = Duration.ofMillis(settings.number("total.timeout", 0, 0, Integer.MAX_VALUE));
		Duration read = given.readTimeout();
		// no single wait may take longer than the whole call, also not the one for the headers in the transport
		this.limitedByTotal = !totalTimeout.isZero() && (read.isZero() || totalTimeout.compareTo(read) < 0);
		this.options = !limitedByTotal ? given
				: new ClientOptions(given.connectTimeout(), totalTimeout, given.proxy(), given.tls(), given.executor(), given.properties());
		this.minDataRate = settings.number("min.data.rate", DEFAULT_MIN_DATA_RATE, 0, Integer.MAX_VALUE);
		this.maxEntitySize = (int) settings.number("max.entity.size", DEFAULT_MAX_ENTITY_SIZE, 0, Integer.MAX_VALUE);
		this.timeouts = new Timeouts(options.readTimeout());
	}

	ClientOptions options() {
		return options;
	}

	Usage usage() {
		return usage;
	}

	Duration totalTimeout() {
		return totalTimeout;
	}

	/** The setting which decides how long a request waits for its response. */
	String waitSetting() {
		return limitedByTotal ? ClientOptions.TOTAL_TIMEOUT : ClientOptions.READ_TIMEOUT;
	}

	/** Bytes per second, zero for no limit. */
	long minDataRate() {
		return minDataRate;
	}

	int maxEntitySize() {
		return maxEntitySize;
	}

	Timeouts timeouts() {
		return timeouts;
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

	/**
	 * For the asynchronous calls of the application.
	 *
	 * @throws IllegalStateException if the connections are closed and the application has no executor of its own
	 */
	ExecutorService executor() {
		if (executor != null) {
			return executor;
		}
		if (isClosed()) {
			throw new IllegalStateException("The client is closed or was replaced, so it cannot run anything. Create a new "
					+ "client or get the service again");
		}
		return internal();
	}

	/** Virtual threads for what the client does itself. After {@link #close()} it rejects every task. */
	synchronized ExecutorService internal() {
		if (ownExecutor == null) {
			ownExecutor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("sjrws-client-", 0).factory());
			if (closed) {
				ownExecutor.shutdown();
			}
		}
		return ownExecutor;
	}

	/**
	 * Closes the connections as soon as the running requests have their response and it is read or closed.
	 * New requests are refused from now on.
	 */
	public void retire() {
		usage.retire(this::close);
	}

	/**
	 * Like {@link #retire()}, but does not wait for ever.
	 *
	 * @param grace how long the requests and their responses get at most, then the connections are closed anyway
	 */
	public void retire(Duration grace) {
		retire();
		if (isClosed()) {
			return;
		}
		if (grace.isZero()) {
			close();
			return;
		}
		// a response which is never closed must not keep the connections for ever
		Thread.ofVirtual().name("sjrws-client-retire").start(() -> {
			try {
				synchronized (this) {
					long end = System.nanoTime() + grace.toNanos();
					for (long rest = grace.toNanos(); !closed && rest > 0; rest = end - System.nanoTime()) {
						TimeUnit.NANOSECONDS.timedWait(this, rest);
					}
				}
				close();
			} catch (InterruptedException e) {
				close();
			}
		});
	}

	/** Waits for the given time, but not longer than until the connections are closed. */
	synchronized void pause(long millis) throws InterruptedException {
		long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
		for (long rest = end - System.nanoTime(); !closed && rest > 0; rest = end - System.nanoTime()) {
			TimeUnit.NANOSECONDS.timedWait(this, rest);
		}
	}

	private synchronized boolean isClosed() {
		return closed;
	}

	/** Closes the connections immediately. An executor of the application is left alone. */
	@Override
	public void close() {
		try {
			synchronized (this) {
				closed = true;
				notifyAll();
				try {
					closeConnector();
				} finally {
					if (ownExecutor != null) {
						ownExecutor.shutdownNow();
					}
				}
			}
		} finally {
			// outside of the monitor, as it runs what responses do at their end
			timeouts.close();
		}
	}
}
