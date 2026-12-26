/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.Usage;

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
	private final Map<Object, ClientRuntime> runtimes = new WeakHashMap<>();

	public ExtensionSet(List<Extension> extensions) {
		this.extensions = List.copyOf(extensions);
	}

	/** The components of a configuration together with these extensions. */
	synchronized ClientRuntime runtime(Config config) {
		return runtimes.computeIfAbsent(config.version(), v -> new ClientRuntime(config, extensions));
	}

	/**
	 * Checks whether the extensions can be used.
	 *
	 * @throws org.eclipse.osgitech.sjrws.common.InvalidComponentException if one of them fails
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
