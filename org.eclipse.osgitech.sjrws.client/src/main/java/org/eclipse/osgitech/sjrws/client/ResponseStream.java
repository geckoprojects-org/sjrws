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

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.Reference;
import java.net.SocketTimeoutException;
import java.time.Duration;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;

/**
 * The entity of a response. Applies the read timeout and the total timeout to it, as the timeout of the
 * HTTP client ends with the headers and a stalled connection would block the reader for ever. Tells
 * when nothing more will be read, so that what the request used can be released.
 */
final class ResponseStream extends InputStream {

	private final Timeouts.Watch watch;
	private final Duration readTimeout;
	private final Duration totalTimeout;
	private final long minRate;

	/**
	 * @param minRate bytes per second the server has to deliver while the client waits, zero for no limit
	 * @param start {@link System#nanoTime()} when the request began, the total timeout counts from there
	 * @param end   runs once: at the end of the entity, when it fails, is closed or is dropped by the application
	 */
	ResponseStream(InputStream in, Timeouts timeouts, Duration readTimeout, Duration totalTimeout, long minRate, long start,
			Runnable end) {
		this.readTimeout = readTimeout;
		this.totalTimeout = totalTimeout;
		this.minRate = minRate;
		watch = new Timeouts.Watch(timeouts, this, in, readTimeout, totalTimeout, minRate, start, end);
		timeouts.add(watch);
	}

	private IOException failed(IOException cause) {
		watch.end();
		return switch (watch.expired()) {
		case 1 -> timeout("The server sent nothing for " + readTimeout.toMillis() + " ms while the response was read, so "
				+ "the response is incomplete. Check the server, or raise " + ClientOptions.READ_TIMEOUT, cause);
		case 2 -> timeout("The response was not complete " + totalTimeout.toMillis() + " ms after the request was sent, the "
				+ "rest is not read. Check the server, or raise " + ClientOptions.TOTAL_TIMEOUT, cause);
		case 3 -> timeout("The server delivered less than " + minRate + " bytes per second while the response was read, so "
				+ "the response is incomplete. Check the server, or lower " + ClientOptions.MIN_DATA_RATE
				+ " (0 for no limit) if it is slow on purpose", cause);
		default -> cause;
		};
	}

	private static IOException timeout(String message, IOException cause) {
		SocketTimeoutException result = new SocketTimeoutException(message);
		result.initCause(cause);
		return result;
	}

	private int done(int n) throws IOException {
		if (n < 0) {
			watch.end();
			if (watch.expired() != 0) {
				// the stream was closed by the watchdog, and some transports report that as the end
				throw failed(null);
			}
		}
		return n;
	}

	@Override
	public int read() throws IOException {
		if (watch.expired() != 0) {
			throw failed(null);
		}
		int n;
		watch.reading(true);
		try {
			n = watch.in().read();
		} catch (IOException e) {
			throw failed(e);
		} finally {
			watch.reading(false);
			// while this is read, it is not dropped
			Reference.reachabilityFence(this);
		}
		watch.received(n < 0 ? 0 : 1);
		return done(n);
	}

	@Override
	public int read(byte[] buffer, int offset, int length) throws IOException {
		if (watch.expired() != 0) {
			throw failed(null);
		}
		if (length == 0) {
			// some libraries wait for the next data here, which keeps what has arrived from the reader
			return 0;
		}
		int n;
		watch.reading(true);
		try {
			n = watch.in().read(buffer, offset, length);
		} catch (IOException e) {
			throw failed(e);
		} finally {
			watch.reading(false);
			Reference.reachabilityFence(this);
		}
		watch.received(n);
		return done(n);
	}

	@Override
	public int available() throws IOException {
		return watch.in().available();
	}

	@Override
	public void close() throws IOException {
		try {
			watch.in().close();
		} finally {
			watch.end();
		}
	}
}
