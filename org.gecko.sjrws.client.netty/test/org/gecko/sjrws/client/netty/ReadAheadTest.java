/*
 * Copyright (c) 2027 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.netty;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** What is received before the application reads it has a limit. */
class ReadAheadTest {

	/** As many blocks as are accepted while nobody reads. */
	private static int accepted(int size) {
		Exchange exchange = new Exchange(null);
		int count = 0;
		while (count < 1_000_000 && exchange.arrived()) {
			exchange.receive(new byte[size]);
			count++;
		}
		return count;
	}

	@Test
	void receivesAheadOnlyUpToALimit() {
		int count = accepted(8192);
		assertTrue(count > 1 && count * 8192 <= 256 * 1024, () -> count + " blocks");
	}

	/** Each array costs more than its content, so many tiny chunks must not count as nearly nothing. */
	@Test
	void tinyChunksDoNotFillTheMemory() {
		int count = accepted(1);
		assertTrue(count < 8192, () -> count + " blocks");
	}
}
