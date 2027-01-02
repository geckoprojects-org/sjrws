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

import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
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
		/** Bytes per second, zero for no limit. */
		private final long minRate;
		/** Waiting time in nanoseconds which is not judged by the rate, so short entities and pauses are fine. */
		private final long grace;
		/** Written by the reader only: bytes so far, and nanoseconds it waited for them in completed reads. */
		private volatile long received;
		private volatile long waited;
		private final AtomicBoolean ended = new AtomicBoolean();
		/** Start of the read which is in progress, or zero. */
		private volatile long waitingSince;
		/** 0 for none, 1 for the read timeout, 2 for the total timeout, 3 for the data rate. */
		private volatile int expired;

		/**
		 * @param readTimeout  how long one read may wait, zero for no limit
		 * @param totalTimeout how long the whole response may take from now on, zero for no limit
		 * @param minRate      bytes per second to receive at least while waiting, zero for no limit
		 * @param end          runs once when the response is complete, closed or given up
		 */
		Watch(Timeouts owner, ResponseStream stream, InputStream in, Duration readTimeout, Duration totalTimeout, long minRate,
				long start, Runnable end) {
			super(stream);
			this.owner = owner;
			this.in = in;
			this.end = end;
			this.readTimeout = readTimeout.toNanos();
			this.limited = !totalTimeout.isZero();
			this.deadline = start + totalTimeout.toNanos();
			this.minRate = minRate;
			this.grace = readTimeout.isZero() ? DEFAULT_GRACE : readTimeout.toNanos();
		}

		InputStream in() {
			return in;
		}

		@SuppressWarnings("NonAtomicOperationOnVolatileField") // only the reader writes
		void reading(boolean now) {
			if (readTimeout != 0 || minRate != 0) {
				long time = System.nanoTime();
				long since = waitingSince;
				if (!now && since != 0) {
					waited += time - since;
				}
				waitingSince = !now ? 0 : time == 0 ? 1 : time;
			}
		}

		/** @param count what a read returned */
		@SuppressWarnings("NonAtomicOperationOnVolatileField") // only the reader writes
		void received(int count) {
			if (count > 0 && minRate != 0) {
				received += count;
			}
		}

		/** Whether the server delivered too little in the time the client waited for it. */
		private boolean trickles(long now, long since) {
			if (minRate == 0) {
				return false;
			}
			long time = waited + (since == 0 ? 0 : now - since);
			return time > grace && received * 1e9 / time < minRate;
		}

		/** @return 0 if no time has run out */
		int expired() {
			return expired;
		}

		boolean ended() {
			return ended.get();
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
			} else if (readTimeout != 0 && since != 0 && now - since > readTimeout) {
				expired = 1;
				abort();
			} else if (trickles(now, since)) {
				expired = 3;
				abort();
			}
		}

		private void abort() {
			try {
				in.close();
			} catch (IOException | RuntimeException e) {
				// a reader gets the reason from the stream
			}
			try {
				end();
			} catch (RuntimeException | LinkageError e) {
				// the same thread watches the other responses of the client
				LOG.log(Level.WARNING, "A response could not be ended completely", e);
			}
		}
	}

	private static final Logger LOG = System.getLogger(Timeouts.class.getName());
	/** Milliseconds. */
	private static final long MAX_PERIOD = 5_000;
	/** Nanoseconds, used without a read timeout. */
	private static final long DEFAULT_GRACE = 30_000_000_000L;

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
