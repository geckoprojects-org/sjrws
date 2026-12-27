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
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.io.Connection;
import org.eclipse.jetty.io.EndPoint;
import org.eclipse.jetty.server.ConnectionMetaData;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.Watchdog;

/**
 * The time a client has to send a request on one connection. Jetty only knows a timeout for a
 * connection on which nothing happens, so a client could send a byte now and then for ever.
 */
final class Deadline implements Watchdog.Watched {

	/** Creates the deadline of each new connection. */
	static final class Factory implements Connection.Listener {

		private final Watchdog watchdog;
		private final long requestNanos;
		private final long idleNanos;

		Factory(Watchdog watchdog, ServerOptions options) {
			this.watchdog = watchdog;
			this.requestNanos = TimeUnit.SECONDS.toNanos(options.requestTimeout());
			this.idleNanos = TimeUnit.SECONDS.toNanos(options.idleTimeout());
		}

		/** Also called for the TLS layer of a connection, which has no requests. */
		@Override
		public void onOpened(Connection connection) {
			if (connection instanceof ConnectionMetaData data) {
				Deadline deadline = new Deadline(connection.getEndPoint(), requestNanos, idleNanos);
				data.setAttribute(ATTRIBUTE, deadline);
				deadline.awaitRequest(requestNanos);
				watchdog.add(deadline);
			}
		}

		@Override
		public void onClosed(Connection connection) {
			if (connection instanceof ConnectionMetaData data && data.getAttribute(ATTRIBUTE) instanceof Deadline deadline) {
				watchdog.remove(deadline);
			}
		}
	}

	private static final String ATTRIBUTE = Deadline.class.getName();

	/** Nothing is expected from the client, or nobody waits for it. */
	private static final int IDLE = 0;
	private static final int AWAITING_REQUEST = 1;
	private static final int READING_BODY = 2;

	private final EndPoint endPoint;
	private final long requestNanos;
	private final long idleNanos;

	/** Written before the state, and read after it. So an old state never meets a later time. */
	private volatile long expires;
	private volatile int state;

	private Deadline(EndPoint endPoint, long requestNanos, long idleNanos) {
		this.endPoint = endPoint;
		this.requestNanos = requestNanos;
		this.idleNanos = idleNanos;
	}

	/** @return the deadline of the connection, {@code null} if the server is not ours */
	static Deadline of(ConnectionMetaData connection) {
		return connection.getAttribute(ATTRIBUTE) instanceof Deadline deadline ? deadline : null;
	}

	private void awaitRequest(long nanos) {
		expires = System.nanoTime() + nanos;
		state = AWAITING_REQUEST;
	}

	/** The headers of a request are complete. Its body has to follow in time, if somebody reads it. */
	void requestStarted() {
		expires = System.nanoTime() + requestNanos;
		state = IDLE;
	}

	/** The response is complete. Has to be called before Jetty is told, which then reads the next request. */
	void requestCompleted() {
		awaitRequest(idleNanos);
	}

	void beforeRead() throws IOException {
		if (System.nanoTime() - expires >= 0) {
			endPoint.close();
			throw new IOException("The request takes too long");
		}
		state = READING_BODY;
	}

	void afterRead() {
		state = IDLE;
	}

	@Override
	public void check(long now) {
		if (state != IDLE && now - expires >= 0) {
			// ends a read which waits for the client
			endPoint.close();
		}
	}
}
