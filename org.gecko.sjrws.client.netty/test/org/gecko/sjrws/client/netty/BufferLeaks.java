/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.netty;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import io.netty.buffer.ByteBufAllocator;
import io.netty.util.ResourceLeakDetector;

/**
 * Fails a test class which lost a buffer of Netty without releasing it. Netty counts its buffers,
 * and a lost one is memory outside the heap which never comes back.
 * <p>
 * Netty only notices a lost buffer when the garbage collector has found it, and only reports it
 * when the next buffer is created. So after every test class this extension asks for a collection
 * and creates buffers. JUnit finds the extension by its service file; the build sets the level
 * of the detection to "paranoid", which tracks every buffer.
 */
public class BufferLeaks implements AfterAllCallback {

	private static final List<String> LEAKS = new CopyOnWriteArrayList<>();
	/** Held here: the logging of the JDK only keeps weak references to its loggers. */
	private static final Logger DETECTOR = Logger.getLogger(ResourceLeakDetector.class.getName());

	static {
		DETECTOR.addHandler(new Handler() {

			@Override
			public void publish(LogRecord record) {
				if (String.valueOf(record.getMessage()).contains("LEAK")) {
					LEAKS.add(record.getMessage());
				}
			}

			@Override
			public void flush() {
				// nothing is buffered
			}

			@Override
			public void close() {
				// nothing to close
			}
		});
	}

	@Override
	public void afterAll(ExtensionContext context) throws InterruptedException {
		for (int attempt = 0; attempt < 5 && LEAKS.isEmpty(); attempt++) {
			System.gc();
			Thread.sleep(50);
			for (int i = 0; i < 200; i++) {
				ByteBufAllocator.DEFAULT.buffer(1).release();
			}
		}
		List<String> found = List.copyOf(LEAKS);
		LEAKS.clear();
		assertEquals(List.of(), found, "buffers of Netty were lost without being released");
	}
}
