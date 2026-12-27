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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** One timer for all waiting requests must give each of them its whole time and none of them more. */
class SuspendTimerTest {

	private static final long TIMEOUT = TimeUnit.MILLISECONDS.toNanos(150);

	@Test
	void requestsExpireButNotBeforeTheirTime() throws InterruptedException {
		SuspendTimer timer = new SuspendTimer(TIMEOUT);
		List<String> order = new CopyOnWriteArrayList<>();
		CountDownLatch done = new CountDownLatch(2);
		AtomicLong early = new AtomicLong();
		for (String name : List.of("first", "second")) {
			long start = System.nanoTime();
			timer.add(() -> {
				early.accumulateAndGet(TIMEOUT - (System.nanoTime() - start), Math::max);
				order.add(name);
				done.countDown();
			});
		}
		assertEquals(2, timer.waiting());
		assertTrue(done.await(10, TimeUnit.SECONDS));
		// each one expires in a thread of its own, so their order is open
		assertEquals(Set.of("first", "second"), Set.copyOf(order));
		assertTrue(early.get() <= 0, "expired " + early.get() + " ns before its time");
		assertEquals(0, timer.waiting());
	}

	/**
	 * The timer of an answered request stays and is used by the next one, which came later: it must not
	 * expire with the time of the first one.
	 */
	@Test
	void requestAfterAnAnsweredOneGetsItsWholeTime() throws InterruptedException {
		SuspendTimer timer = new SuspendTimer(TIMEOUT);
		AtomicBoolean answered = new AtomicBoolean();
		SuspendTimer.Entry first = timer.add(() -> answered.set(true));
		timer.cancel(first);
		timer.cancel(first);
		assertEquals(0, timer.waiting());
		// nearly at the end of the time of the first one
		long wait = System.nanoTime() + TIMEOUT * 2 / 3;
		while (System.nanoTime() - wait < 0) {
			Thread.onSpinWait();
		}
		CountDownLatch expired = new CountDownLatch(1);
		AtomicLong after = new AtomicLong();
		long start = System.nanoTime();
		timer.add(() -> {
			after.set(System.nanoTime() - start);
			expired.countDown();
		});
		assertTrue(expired.await(10, TimeUnit.SECONDS));
		assertTrue(after.get() >= TIMEOUT, "expired after " + after.get() + " ns");
		assertFalse(answered.get(), "an answered request expired");
		assertEquals(0, timer.waiting());
	}

	/** After a pause without requests the timer has ended, and the next request starts it again. */
	@Test
	void timerStartsAgainAfterAPause() throws InterruptedException {
		SuspendTimer timer = new SuspendTimer(TimeUnit.MILLISECONDS.toNanos(20));
		for (int i = 0; i < 3; i++) {
			CountDownLatch expired = new CountDownLatch(1);
			timer.add(expired::countDown);
			assertTrue(expired.await(10, TimeUnit.SECONDS), "round " + i);
		}
	}
}
