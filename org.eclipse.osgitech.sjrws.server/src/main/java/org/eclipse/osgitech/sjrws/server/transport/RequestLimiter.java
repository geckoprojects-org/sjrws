/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.transport;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.common.Headers;

import jakarta.ws.rs.core.HttpHeaders;

/**
 * Limits the number of requests which are processed at the same time, for transports whose server
 * cannot do it. Other requests wait for a moment, so that a short peak causes no errors. After that
 * they are rejected, because a quick answer is better than running out of memory.
 * <p>
 * A request counts while a thread works for it in {@link RequestHandler#handle}. Suspended requests
 * and event streams need no thread, the handler has a limit of its own for them. So clients which
 * wait for a long time do not keep others from being served.
 */
public final class RequestLimiter implements RequestHandler {

	private static final Logger LOG = System.getLogger(RequestLimiter.class.getName());

	private static final long MAX_WAIT_MILLIS = 1000;

	private final RequestHandler handler;
	private final int limit;
	private final Semaphore permits;
	private volatile boolean stopping;

	public RequestLimiter(RequestHandler handler, ServerOptions options) {
		this.handler = handler;
		this.limit = options.maxRequests();
		this.permits = new Semaphore(limit);
	}

	@Override
	public void handle(Exchange exchange) {
		if (!acquire()) {
			reject(exchange);
			return;
		}
		try {
			handler.handle(exchange);
		} finally {
			permits.release();
		}
	}

	/** Only virtual threads wait. The threads of a servlet container are rare, others need them too. */
	private boolean acquire() {
		if (stopping) {
			return false;
		}
		if (permits.tryAcquire()) {
			return true;
		}
		try {
			return Thread.currentThread().isVirtual() && permits.tryAcquire(MAX_WAIT_MILLIS, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private void reject(Exchange exchange) {
		try {
			Headers<String> headers = new Headers<>();
			headers.putSingle(HttpHeaders.RETRY_AFTER, "1");
			if (stopping) {
				// the client has to use another connection for the next attempt
				headers.putSingle("Connection", "close");
			}
			exchange.commit(503, headers, 0).close();
			exchange.close();
		} catch (IOException e) {
			LOG.log(Level.DEBUG, "The client is gone", e);
			exchange.abort();
		}
	}

	/**
	 * Waits until all requests are complete. New ones are rejected from now on, also for a server which
	 * cannot close its port first. Otherwise they would get the permits this method waits for.
	 * Suspended requests and event streams are ended, see {@link RequestHandler#endSuspended}.
	 */
	public void awaitIdle(int seconds) {
		stopping = true;
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
		// at once, they must not wait until slow requests are complete
		handler.endSuspended(0);
		try {
			permits.tryAcquire(limit, seconds, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return;
		}
		// those which were suspended in the meantime, and the time to send the last responses
		handler.endSuspended(Math.max(0, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime())));
	}
}
