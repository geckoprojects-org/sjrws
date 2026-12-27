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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

/**
 * The timeout of the server for requests which wait for their response. All of them wait for the
 * same time, so they expire in the order in which they came, and one timer for the oldest one is
 * enough. A timer for each request would wake the scheduler of the common pool for every request,
 * although nearly all of them are answered long before.
 * <p>
 * It needs no thread of its own and keeps nothing but the requests which still wait.
 */
final class SuspendTimer {

	/** A request which waits. Removed when it is answered, so that it does not stay until its time is over. */
	static final class Entry {

		private final long deadline;
		private final Runnable expired;
		private Entry previous;
		private Entry next;
		private boolean waiting = true;

		private Entry(long deadline, Runnable expired) {
			this.deadline = deadline;
			this.expired = expired;
		}
	}

	private final long timeoutNanos;
	/** The oldest one, guarded by this like the other two. */
	private Entry first;
	private Entry last;
	/** Whether a timer is running. It is not cancelled when nobody waits any more, the next request uses it. */
	private boolean scheduled;

	SuspendTimer(int timeoutSeconds) {
		this(TimeUnit.SECONDS.toNanos(timeoutSeconds));
	}

	/** For tests, which do not want to wait for seconds. */
	SuspendTimer(long timeoutNanos) {
		this.timeoutNanos = timeoutNanos;
	}

	/**
	 * @param expired called by a virtual thread of its own when the time is over, unless {@link #cancel} was called before
	 */
	Entry add(Runnable expired) {
		Entry entry = new Entry(System.nanoTime() + timeoutNanos, expired);
		boolean schedule;
		synchronized (this) {
			entry.previous = last;
			if (last == null) {
				first = entry;
			} else {
				last.next = entry;
			}
			last = entry;
			schedule = !scheduled;
			scheduled = true;
		}
		if (schedule) {
			schedule(timeoutNanos);
		}
		return entry;
	}

	/** The request does not wait any more. Can be called more than once. */
	synchronized void cancel(Entry entry) {
		if (entry.waiting) {
			unlink(entry);
		}
	}

	private void unlink(Entry entry) {
		entry.waiting = false;
		if (entry.previous == null) {
			first = entry.next;
		} else {
			entry.previous.next = entry.next;
		}
		if (entry.next == null) {
			last = entry.previous;
		} else {
			entry.next.previous = entry.previous;
		}
		entry.previous = null;
		entry.next = null;
	}

	private void schedule(long nanos) {
		// the scheduler of the common pool only starts threads, so it is never blocked
		ForkJoinPool.commonPool().schedule(this::expire, Math.max(0, nanos), TimeUnit.NANOSECONDS);
	}

	private void expire() {
		List<Entry> overdue = new ArrayList<>(2);
		long now = System.nanoTime();
		long wait = -1;
		synchronized (this) {
			while (first != null && first.deadline - now <= 0) {
				overdue.add(first);
				unlink(first);
			}
			if (first == null) {
				scheduled = false;
			} else {
				wait = first.deadline - now;
			}
		}
		if (wait >= 0) {
			schedule(wait);
		}
		for (Entry entry : overdue) {
			Thread.startVirtualThread(entry.expired);
		}
	}

	/** For tests: the number of requests which wait. */
	synchronized int waiting() {
		int count = 0;
		for (Entry entry = first; entry != null; entry = entry.next) {
			count++;
		}
		return count;
	}
}
