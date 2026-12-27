/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.transport;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ends what a client delays for too long, for transports whose server has no timeout for it. A slow
 * client would otherwise keep a connection or a request for ever.
 * <p>
 * One virtual thread looks at everything which is watched, a few times within the timeout. That is
 * cheaper than a timer for each read or write, and exact enough.
 */
public final class Watchdog implements AutoCloseable {

	/** Something which a client can delay. */
	@FunctionalInterface
	public interface Watched {

		/**
		 * Called again and again. Has to end what takes too long, and must neither block nor throw.
		 *
		 * @param now the value of {@link System#nanoTime()}
		 */
		void check(long now);
	}

	private static final Logger LOG = System.getLogger(Watchdog.class.getName());

	/** A timeout is exceeded by at most this part of it. */
	private static final int CHECKS = 8;

	private final Set<Watched> watched = ConcurrentHashMap.newKeySet();
	private final Thread thread;

	/** @param timeoutSeconds the shortest timeout which is watched */
	public Watchdog(int timeoutSeconds) {
		long pause = Math.max(50, timeoutSeconds * 1000L / CHECKS);
		thread = Thread.ofVirtual().name("sjrws-watchdog").start(() -> run(pause));
	}

	private void run(long pause) {
		try {
			while (true) {
				Thread.sleep(pause);
				long now = System.nanoTime();
				for (Watched each : watched) {
					try {
						each.check(now);
					} catch (RuntimeException e) {
						LOG.log(Level.WARNING, "A timeout could not be applied, the connection may stay open. This is a bug of the transport", e);
					}
				}
			}
		} catch (InterruptedException e) {
			// closed
		}
	}

	public void add(Watched each) {
		watched.add(each);
	}

	public void remove(Watched each) {
		watched.remove(each);
	}

	/** Stops the thread before it returns. */
	@Override
	public void close() {
		thread.interrupt();
		boolean interrupted = false;
		while (thread.isAlive()) {
			try {
				thread.join();
			} catch (InterruptedException e) {
				interrupted = true;
			}
		}
		watched.clear();
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}
}
