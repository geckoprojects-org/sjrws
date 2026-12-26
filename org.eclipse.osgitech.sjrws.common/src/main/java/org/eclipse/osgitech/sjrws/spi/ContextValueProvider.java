/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.spi;

import jakarta.ws.rs.container.ContainerRequestContext;

/**
 * Makes an additional type available for {@code @Context} injection. Register it like any other
 * provider, for example from a {@link jakarta.ws.rs.core.Feature}.
 * <p>
 * The value is created on first use in a request, shared for the rest of it and released when
 * the request is complete.
 *
 * @param <T> the type which can be injected
 */
public interface ContextValueProvider<T> {

	/** The type which can be injected. */
	Class<T> type();

	/** Creates the value for the given request. */
	T create(ContainerRequestContext request);

	/** Called when the request is complete. */
	default void release(T value, ContainerRequestContext request) {
		// nothing to release by default
	}
}
