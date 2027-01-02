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

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

import org.gecko.sjrws.common.Config;
import org.gecko.sjrws.common.Usage;

/**
 * Extensions which are added to a client from outside, and everything that is derived from them. When
 * extensions come or go the set is replaced as a whole. So a request sees either all or nothing of a
 * change, and nothing of an old set stays behind in a client which is not used for a while.
 */
public final class ExtensionSet {

	/** An instance with the contracts for which it is used. */
	public record Extension(Object instance, Collection<Class<?>> contracts) {
	}

	private final List<Extension> extensions;
	private final Usage usage = new Usage();

	/** By the version of the configuration. The entry disappears with the last target that has it. */
	private final Map<Object, Entry> runtimes = new WeakHashMap<>();

	public ExtensionSet(List<Extension> extensions) {
		this.extensions = List.copyOf(extensions);
	}

	/** The components of a configuration together with these extensions. */
	ClientRuntime runtime(Config config) {
		for (;;) {
			Entry entry;
			boolean mine = false;
			synchronized (this) {
				entry = runtimes.get(config.version());
				if (entry == null) {
					entry = new Entry();
					runtimes.put(config.version(), entry);
					mine = true;
				}
			}
			ClientRuntime runtime = mine ? create(config, entry) : entry.await();
			if (runtime != null) {
				return runtime;
			}
			// the thread which created it has failed and reports it, this one finds out itself
		}
	}

	/** Without the monitor: features and constructors of the application run here. */
	private ClientRuntime create(Config config, Entry entry) {
		ClientRuntime runtime = null;
		try {
			runtime = new ClientRuntime(config, extensions);
			return runtime;
		} finally {
			if (runtime == null) {
				synchronized (this) {
					runtimes.remove(config.version(), entry);
				}
			}
			entry.complete(runtime);
		}
	}

	/** What one thread creates and the others wait for. */
	private static final class Entry {

		private final CompletableFuture<ClientRuntime> result = new CompletableFuture<>();
		private volatile Thread creator = Thread.currentThread();

		void complete(ClientRuntime runtime) {
			creator = null;
			result.complete(runtime);
		}

		/** @return {@code null} if it could not be created */
		ClientRuntime await() {
			if (creator == Thread.currentThread()) {
				throw new IllegalStateException("A feature or a provider sends a request with the client for which it is just being "
						+ "configured, so it would wait for itself. Use another client there");
			}
			return result.join();
		}
	}

	/**
	 * Checks whether the extensions can be used.
	 *
	 * @throws org.gecko.sjrws.common.InvalidComponentException if one of them fails
	 */
	public void validate(Config config) {
		runtime(config);
	}

	boolean enter() {
		return usage.enter();
	}

	void leave() {
		usage.leave();
	}

	/** Must only be called after the set was replaced. */
	public void retire(Runnable idle) {
		usage.retire(idle);
	}
}
