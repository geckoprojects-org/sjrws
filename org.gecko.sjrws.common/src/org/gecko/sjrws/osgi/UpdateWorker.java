/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.osgi;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.gecko.sjrws.common.ContextLookup;

/**
 * Runs an update after changes, in a virtual thread which only exists while there is something to
 * do. Changes in quick succession are handled by one update, and there is never more than one at a
 * time. So service events do not need to do any work, and no lock is held while the update calls
 * the framework or other bundles.
 */
public final class UpdateWorker {

	private static final Logger LOG = System.getLogger(UpdateWorker.class.getName());

	private final String name;
	private final Runnable update;
	private CompletableFuture<Void> next;
	private Thread thread;

	public UpdateWorker(String name, Runnable update) {
		this.name = name;
		this.update = update;
	}

	/** @return completed by the first update which starts after this call, never exceptionally */
	public synchronized CompletableFuture<Void> schedule() {
		if (next == null) {
			next = new CompletableFuture<>();
		}
		CompletableFuture<Void> result = next;
		if (thread == null) {
			thread = Thread.ofVirtual().name(name).unstarted(this::work);
			thread.start();
		}
		return result;
	}

	private synchronized CompletableFuture<Void> take() {
		CompletableFuture<Void> result = next;
		next = null;
		if (result == null) {
			thread = null;
		}
		return result;
	}

	private void work() {
		for (CompletableFuture<Void> pass = take(); pass != null; pass = take()) {
			try {
				update.run();
			} catch (RuntimeException | Error e) {
				LOG.log(Level.ERROR, name + ": the update after a change of services or of the configuration was aborted, so changes"
						+ " may be missing until the next one. Nothing that a service or a configuration does should lead to this:"
						+ " please report it with this stack trace, which also shows what was called last", e);
			} finally {
				pass.complete(null);
			}
		}
	}

	private synchronized boolean isWorker() {
		return Thread.currentThread() == thread;
	}

	/**
	 * Waits, but only for a limited time and never for itself: neither the update nor a request, which
	 * can unregister the service it is using, waits for its own end.
	 */
	public void await(CompletableFuture<Void> future, long seconds) {
		if (isWorker() || ContextLookup.CURRENT.isBound()) {
			return;
		}
		try {
			future.get(seconds, TimeUnit.SECONDS);
		} catch (TimeoutException e) {
			LOG.log(Level.WARNING, "{0}: the update after a change of services was not complete after {1} seconds, the caller"
					+ " does not wait any longer. The update goes on, nothing is lost. If this only happens while the"
					+ " framework starts or on a slow or busy machine, the update just took that long and nothing has to be"
					+ " done. Otherwise either a request is still using a service, which is released when the request is"
					+ " complete. Or the update itself is waiting, for example for a service listener that wants a lock"
					+ " which this thread ({2}) holds: do not register or unregister services while holding a lock that a"
					+ " listener needs", name, seconds, Thread.currentThread().getName());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (ExecutionException e) {
			LOG.log(Level.DEBUG, "The update failed", e);
		}
	}
}
