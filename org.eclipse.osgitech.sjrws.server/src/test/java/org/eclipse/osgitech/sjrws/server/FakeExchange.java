/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.server.transport.Exchange;

import jakarta.ws.rs.core.MultivaluedMap;

/** An exchange in memory, to test the request processing without a transport. */
class FakeExchange implements Exchange {

	private final String method;
	private final String path;
	private final String query;
	private final Headers<String> headers = new Headers<>();
	private final ByteArrayOutputStream out = new ByteArrayOutputStream();
	private final CountDownLatch done = new CountDownLatch(1);
	private final CountDownLatch flushed = new CountDownLatch(1);
	private byte[] body = new byte[0];

	volatile int status = -1;
	volatile MultivaluedMap<String, String> responseHeaders;
	volatile boolean closed;
	volatile boolean aborted;

	/** Lets the connection fail as if the client was gone. */
	volatile boolean failWrites;
	volatile boolean suspended;
	private volatile Runnable onDisconnect;

	/** Counts the flushes which have reached the client. */
	final AtomicInteger flushes = new AtomicInteger();
	/** While it is set, every flush needs a permit, as if the client was slow. */
	volatile Semaphore slow;
	/** Gets a permit for every flush which waits for the slow client. */
	final Semaphore held = new Semaphore(0);

	FakeExchange(String method, String target) {
		this.method = method;
		int q = target.indexOf('?');
		this.path = q < 0 ? target : target.substring(0, q);
		this.query = q < 0 ? null : target.substring(q + 1);
		headers.putSingle("Host", "localhost");
	}

	/** The body of the request with its Content-Length. */
	FakeExchange body(String text) {
		body = text.getBytes(StandardCharsets.UTF_8);
		headers.putSingle("Content-Length", Integer.toString(body.length));
		return this;
	}

	FakeExchange header(String name, String value) {
		headers.add(name, value);
		return this;
	}

	@Override
	public String method() {
		return method;
	}

	@Override
	public String rawPath() {
		return path;
	}

	@Override
	public String rawQuery() {
		return query;
	}

	@Override
	public MultivaluedMap<String, String> headers() {
		return headers;
	}

	@Override
	public InputStream body() {
		return new ByteArrayInputStream(body);
	}

	@Override
	public boolean secure() {
		return false;
	}

	@Override
	public String localAuthority() {
		return "localhost:1";
	}

	@Override
	public void suspend() {
		suspended = true;
	}

	@Override
	public boolean onDisconnect(Runnable listener) {
		onDisconnect = listener;
		return true;
	}

	/** The client closes the connection. */
	void disconnect() {
		onDisconnect.run();
	}

	@Override
	public OutputStream commit(int status, MultivaluedMap<String, String> headers, long length) throws IOException {
		this.status = status;
		this.responseHeaders = headers;
		return new OutputStream() {

			@Override
			public void write(int b) throws IOException {
				if (failWrites) {
					throw new IOException("The client is gone");
				}
				synchronized (out) {
					out.write(b);
				}
			}

			@Override
			public void flush() throws IOException {
				if (failWrites) {
					throw new IOException("The client is gone");
				}
				Semaphore permits = slow;
				if (permits != null) {
					held.release();
					permits.acquireUninterruptibly();
				}
				flushes.incrementAndGet();
				flushed.countDown();
			}
		};
	}

	@Override
	public void close() {
		closed = true;
		done.countDown();
	}

	@Override
	public void abort() {
		aborted = true;
		done.countDown();
	}

	/** Waits until the exchange is closed or aborted. */
	FakeExchange await() throws InterruptedException {
		if (!done.await(10, TimeUnit.SECONDS)) {
			throw new AssertionError("The exchange was not completed: " + this);
		}
		return this;
	}

	/** Waits until the first part of a streamed response has reached the client. */
	FakeExchange awaitFlush() throws InterruptedException {
		if (!flushed.await(10, TimeUnit.SECONDS)) {
			throw new AssertionError("Nothing was flushed: " + this);
		}
		return this;
	}

	String text() {
		synchronized (out) {
			return out.toString(StandardCharsets.UTF_8);
		}
	}

	String responseHeader(String name) {
		return responseHeaders == null ? null : responseHeaders.getFirst(name);
	}

	@Override
	public String toString() {
		return method + ' ' + path + " -> " + status + (aborted ? " aborted" : closed ? "" : " open") + " [" + text() + "] "
				+ (responseHeaders == null ? "" : responseHeaders);
	}
}
