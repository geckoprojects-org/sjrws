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

/** Source of the values for {@code @Context} injection. */
@FunctionalInterface
public interface ContextLookup {

	/** The lookup of the request which is processed by the current thread. */
	ScopedValue<ContextLookup> CURRENT = ScopedValue.newInstance();

	/** @return the value or {@code null} if this lookup does not know the type */
	Object lookup(Class<?> type);
}
