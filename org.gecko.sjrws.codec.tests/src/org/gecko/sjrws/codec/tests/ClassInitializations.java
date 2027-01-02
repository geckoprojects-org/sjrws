/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.codec.tests;

import java.util.concurrent.atomic.AtomicInteger;

/** Counts how often {@link InitializationProbe} was initialized, without initializing it itself. */
final class ClassInitializations {

	static final AtomicInteger COUNT = new AtomicInteger();

	private ClassInitializations() {
	}
}
