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
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Watches the responses of a client which are not read completely yet. One virtual thread does it for
 * all of them. It only exists while there is something to watch, and closing the client ends it.
 */
final class Timeouts {

	/**
	 * What has to be done for a response, without a reference to the stream the application reads. So a
	 * response that the application dropped without closing it is noticed, and its connection is closed.
	 */
	static final class Watch extends WeakReference<ResponseStream> {

		private final Timeouts owner;
		private final InputStream in;
		private final Runnable end;
		/** Nanoseconds, zero for no limit. */
		private final long readTimeout;
		private final long deadline;
		private final boolean limited;
		private final AtomicBoolean ended = new AtomicBoolean();
		/** Start of the read which is in progress, or zero. */
		private volatile long waitingSince;
		/** 0 for none, 1 for the read timeout, 2 for the total timeout. */
		private volatile int expired;

		/**
		 * @param readTimeout  how long one read may wait, zero for no limit
		 * @param totalTimeout how long the whole response may take from now on, zero for no limit
		 * @param end          runs once when the response is complete, closed or given up
		 */
		Watch(Timeouts owner, ResponseStream stream, InputStream in, Duration readTimeout, Duration totalTimeout, long start,
				Runnable end) {
			super(stream);
			this.owner = owner;
			this.in = in;
			this.end = end;
			this.readTimeout = readTimeout.toNanos();
			this.limited = !totalTimeout.isZero();
			this.deadline = start + totalTimeout.toNanos();
		}

		InputStream in() {
			return in;
		}

		void reading(boolean now) {
			if (readTimeout != 0) {
				long time = now ? System.nanoTime() : 0;
				waitingSince = now && time == 0 ? 1 : time;
			}
		}

		/** @return 0 if no time has run out */
		int expired() {
			return expired;
		}

		/** The response needs nothing any more. */
		void end() {
			if (ended.compareAndSet(false, true)) {
				owner.watched.remove(this);
				end.run();
			}
		}

		private void check(long now) {
			long since = waitingSince;
			if (get() == null) {
				// nobody can read or close it any more
				abort();
			} else if (limited && now - deadline > 0) {
				expired = 2;
				abort();
			} else if (since != 0 && now - since > readTimeout) {
				expired = 1;
				abort();
			}
		}

		private void abort() {
			try {
				in.close();
			} catch (IOException | RuntimeException e) {
				// a reader gets the reason from the stream
			}
			end();
		}
	}

	/** Milliseconds. */
	private static final long MAX_PERIOD = 5_000;

	private final Set<Watch> watched = ConcurrentHashMap.newKeySet();
	private final long period;
	/** Guarded by this. */
	private Thread thread;
	private boolean closed;

	/** @param shortest the shortest time to watch, it is noticed a quarter later at most. Zero if there is none */
	Timeouts(Duration shortest) {
		// without a timeout there are only dropped responses to find
		period = shortest.isZero() ? MAX_PERIOD : Math.clamp(shortest.toMillis() / 4, 1, MAX_PERIOD);
	}

	void add(Watch watch) {
		watched.add(watch);
		boolean abort;
		synchronized (this) {
			abort = closed;
			if (!closed && thread == null) {
				thread = Thread.ofVirtual().name("sjrws-client-timeouts").start(this::run);
			}
		}
		if (abort) {
			watch.abort();
		}
	}

	private void run() {
		try {
			for (;;) {
				Thread.sleep(period);
				long now = System.nanoTime();
				watched.forEach(w -> w.check(now));
				synchronized (this) {
					// an entry is added before the thread is looked at, so none is missed
					if (watched.isEmpty() || closed) {
						thread = null;
						return;
					}
				}
			}
		} catch (InterruptedException e) {
			// closed
		}
	}

	/** Ends everything that is watched. */
	void close() {
		Thread running;
		synchronized (this) {
			closed = true;
			running = thread;
			thread = null;
		}
		if (running != null) {
			running.interrupt();
		}
		watched.forEach(Watch::abort);
	}
}
