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

/**
 * No test touches this class. It is only initialized when something loads it by its name, e.g. because a
 * request body named it.
 */
public final class InitializationProbe {

	static {
		ClassInitializations.COUNT.incrementAndGet();
	}

	private InitializationProbe() {
	}
}
