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
 * cannot do it. A quick answer is better than running out of memory.
 */
public final class RequestLimiter implements RequestHandler {

	private static final Logger LOG = System.getLogger(RequestLimiter.class.getName());

	private final RequestHandler handler;
	private final int limit;
	private final Semaphore permits;

	public RequestLimiter(RequestHandler handler, ServerOptions options) {
		this.handler = handler;
		this.limit = options.maxRequests();
		this.permits = new Semaphore(limit);
	}

	@Override
	public void handle(Exchange exchange) {
		if (!permits.tryAcquire()) {
			reject(exchange);
			return;
		}
		try {
			handler.handle(exchange);
		} finally {
			permits.release();
		}
	}

	private static void reject(Exchange exchange) {
		try {
			Headers<String> headers = new Headers<>();
			headers.putSingle(HttpHeaders.RETRY_AFTER, "1");
			exchange.commit(503, headers, 0).close();
			exchange.close();
		} catch (IOException e) {
			LOG.log(Level.DEBUG, "The client is gone", e);
			exchange.abort();
		}
	}

	/** Waits until all requests are complete. New ones are rejected after this call. */
	public void awaitIdle(int seconds) {
		try {
			permits.tryAcquire(limit, seconds, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
