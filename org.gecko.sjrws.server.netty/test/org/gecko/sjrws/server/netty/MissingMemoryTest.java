/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.netty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.gecko.sjrws.server.transport.ServerOptions;
import org.junit.jupiter.api.Test;

import io.netty.channel.embedded.EmbeddedChannel;

class MissingMemoryTest {

	@Test
	void missingMemoryIsReportedOnceAndOtherFailuresAreNot() {
		List<LogRecord> records = new CopyOnWriteArrayList<>();
		Handler handler = new Handler() {

			@Override
			public void publish(LogRecord record) {
				records.add(record);
			}

			@Override
			public void flush() {
				// nothing is buffered
			}

			@Override
			public void close() {
				// nothing to close
			}
		};
		Logger logger = Logger.getLogger(Connection.class.getName());
		logger.addHandler(handler);
		try {
			fail(new IOException("Connection reset"));
			assertEquals(0, records.size());
			fail(new OutOfMemoryError("Cannot reserve direct buffer memory"));
			fail(new OutOfMemoryError("Cannot reserve direct buffer memory"));
		} finally {
			logger.removeHandler(handler);
		}
		assertEquals(1, records.size());
		assertTrue(records.getFirst().getMessage().contains("MaxDirectMemorySize"), records.getFirst().getMessage());
	}

	private static void fail(Throwable cause) {
		EmbeddedChannel channel = new EmbeddedChannel(new Connection(null, ServerOptions.of(Map.of()), Runnable::run));
		channel.pipeline().fireExceptionCaught(cause);
		channel.runPendingTasks();
		assertFalse(channel.isOpen());
	}
}
