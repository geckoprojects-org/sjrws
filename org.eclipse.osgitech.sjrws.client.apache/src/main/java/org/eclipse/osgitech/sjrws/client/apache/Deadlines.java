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

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;

/**
 * Ends the requests which have waited for their response as long as the read timeout. The thread of the
 * caller does the exchange and cannot watch the time, so one virtual thread does it for all requests.
 * It only exists while requests run, and wakes up once per timeout, as every request has the same.
 */
final class Deadlines {

	/** A request which waits for its response, and what has to be ended if that takes too long. */
	static final class Call {

		private static final int RUNNING = 0;
		private static final int DONE = 1;
		private static final int EXPIRED = 2;

		private final HttpUriRequestBase request;
		private final InputStream body;
		/** As of {@link System#nanoTime()}. */
		private final long deadline;
		private final AtomicInteger state = new AtomicInteger(RUNNING);
		/** The addresses of the server while the caller waits for them. */
		private volatile CompletableFuture<InetAddress[]> lookup;

		/** @param body the entity of the request, or {@code null} */
		Call(HttpUriRequestBase request, InputStream body, long deadline) {
			this.request = request;
			this.body = body;
			this.deadline = deadline;
		}

		/** @return whether the response came in time. Otherwise the request is cancelled, now or in a moment */
		boolean finish() {
			return state.compareAndSet(RUNNING, DONE);
		}

		boolean expired() {
			return state.get() == EXPIRED;
		}

		/** The caller is about to wait for this. It is given up when the time has run out. */
		void lookup(CompletableFuture<InetAddress[]> addresses) {
			lookup = addresses;
			if (expired()) {
				addresses.cancel(false);
			}
		}

		/** Everything the caller can wait for ends: the connection, the entity it reads and the lookup of the name. */
		private void expire() {
			if (!state.compareAndSet(RUNNING, EXPIRED)) {
				return;
			}
			request.cancel();
			CompletableFuture<InetAddress[]> addresses = lookup;
			if (addresses != null) {
				addresses.cancel(false);
			}
			if (body != null) {
				try {
					body.close();
				} catch (IOException | RuntimeException e) {
					// the request has ended anyway
				}
			}
		}
	}

	private final Set<Call> running = ConcurrentHashMap.newKeySet();
	/** Nanoseconds. */
	private final long timeout;
	/** Guarded by this. */
	private Thread thread;
	private boolean closed;

	/** @param timeout nanoseconds every request has, more than zero */
	Deadlines(long timeout) {
		this.timeout = timeout;
	}

	void add(Call call) {
		running.add(call);
		synchronized (this) {
			// requests of a closed client fail on their own
			if (thread == null && !closed) {
				thread = Thread.ofVirtual().name("sjrws-client-apache-timeouts").start(this::run);
			}
		}
	}

	void remove(Call call) {
		running.remove(call);
	}

	private void run() {
		try {
			// who comes later has a later deadline, so nobody has to wake this thread
			long wait = timeout;
			for (;;) {
				Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
				long now = System.nanoTime();
				long next = timeout;
				for (Call call : running) {
					long rest = call.deadline - now;
					if (rest <= 0) {
						call.expire();
						running.remove(call);
					} else {
						next = Math.min(next, rest);
					}
				}
				wait = next;
				synchronized (this) {
					// a request is added before the thread is looked at, so none is missed
					if (running.isEmpty() || closed) {
						thread = null;
						return;
					}
				}
			}
		} catch (InterruptedException e) {
			// closed
		}
	}

	/** Ends the thread. The requests end because their connections are closed. */
	void close() {
		Thread current;
		synchronized (this) {
			closed = true;
			current = thread;
			thread = null;
		}
		if (current != null) {
			current.interrupt();
		}
	}
}
