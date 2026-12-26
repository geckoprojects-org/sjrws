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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Applies the read timeout to the entity. The timeout of the HTTP client ends with the headers,
 * so a stalled connection would block the reader for ever.
 */
final class TimeoutInputStream extends FilterInputStream {

	private final long timeout;
	private Future<?> watchdog;
	private volatile long waitingSince;
	private volatile boolean expired;

	TimeoutInputStream(InputStream in, Duration timeout) {
		super(in);
		this.timeout = timeout.toNanos();
	}

	private interface Read {
		int run() throws IOException;
	}

	private int timed(Read read) throws IOException {
		if (watchdog == null) {
			watchdog = ForkJoinPool.commonPool().scheduleWithFixedDelay(this::check, timeout, Math.max(1, timeout / 4),
					TimeUnit.NANOSECONDS);
		}
		long now = System.nanoTime();
		waitingSince = now == 0 ? 1 : now;
		int n;
		try {
			n = read.run();
		} catch (IOException e) {
			stop();
			throw expired ? timeout() : e;
		} finally {
			waitingSince = 0;
		}
		if (n < 0) {
			stop();
			if (expired) {
				throw timeout();
			}
		}
		return n;
	}

	private static IOException timeout() {
		return new SocketTimeoutException("Timeout while reading the response");
	}

	private void check() {
		long since = waitingSince;
		if (since != 0 && System.nanoTime() - since > timeout) {
			expired = true;
			try {
				in.close();
			} catch (IOException e) {
				// the reader gets the timeout
			}
		}
	}

	private void stop() {
		if (watchdog != null) {
			watchdog.cancel(false);
		}
	}

	@Override
	public int read() throws IOException {
		return timed(in::read);
	}

	@Override
	public int read(byte[] buffer, int offset, int length) throws IOException {
		return timed(() -> in.read(buffer, offset, length));
	}

	@Override
	public void close() throws IOException {
		stop();
		in.close();
	}
}
