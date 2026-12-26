/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import org.eclipse.osgitech.sjrws.spi.InjectionProvider;

/** Source of the values for {@code @Context} injection. */
@FunctionalInterface
public interface ContextLookup {

	/** The lookup of the request which is processed by the current thread. */
	ScopedValue<ContextLookup> CURRENT = ScopedValue.newInstance();

	/** @return the value or {@code null} if this lookup does not know the type */
	Object lookup(Class<?> type);

	/**
	 * The value for the rest of the request, which is released at its end.
	 *
	 * @return {@code null} if this lookup has no end
	 */
	default Object value(InjectionProvider.Injection injection) {
		return null;
	}

	/**
	 * The value which can be handed to what lives only as long as this request, and which stays valid in
	 * every thread until the request is complete.
	 *
	 * @return {@code null} if there is no such value, then a proxy for the current thread is used
	 */
	default Object direct(Class<?> type) {
		return null;
	}
}
