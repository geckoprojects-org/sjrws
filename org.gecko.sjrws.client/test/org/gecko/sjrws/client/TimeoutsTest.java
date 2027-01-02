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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.client.Timeouts.Watch;
import org.junit.jupiter.api.Test;

class TimeoutsTest {

	/** One thread watches all responses of a client, so the failure of one must not take the limits of the others. */
	@Test
	void failureAtTheEndOfAResponseDoesNotStopTheWatching() throws Exception {
		Timeouts timeouts = new Timeouts(Duration.ofMillis(40));
		CountDownLatch failed = new CountDownLatch(1);
		CountDownLatch ended = new CountDownLatch(1);
		timeouts.add(dropped(timeouts, () -> {
			failed.countDown();
			throw new IllegalStateException("wanted by the test");
		}));
		assertTrue(failed.await(5, TimeUnit.SECONDS));
		timeouts.add(dropped(timeouts, ended::countDown));
		assertTrue(ended.await(5, TimeUnit.SECONDS), "nobody watches any more");
		timeouts.close();
	}

	/** A response which nobody can read any more, its end is due at once. */
	private static Watch dropped(Timeouts timeouts, Runnable end) {
		return new Watch(timeouts, null, InputStream.nullInputStream(), Duration.ZERO, Duration.ofMillis(1), 0,
				System.nanoTime(), end);
	}
}
