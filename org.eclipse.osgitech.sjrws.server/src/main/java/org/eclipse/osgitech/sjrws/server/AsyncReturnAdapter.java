/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import java.util.concurrent.CompletionStage;

/** Lets resource methods return other asynchronous types than {@link CompletionStage}. */
public interface AsyncReturnAdapter {

	/** Tells whether this adapter converts values of the given return type. */
	boolean supports(Class<?> type);

	CompletionStage<?> toCompletionStage(Object value);

	AsyncReturnAdapter COMPLETION_STAGE = new AsyncReturnAdapter() {

		@Override
		public boolean supports(Class<?> type) {
			return CompletionStage.class.isAssignableFrom(type);
		}

		@Override
		public CompletionStage<?> toCompletionStage(Object value) {
			return (CompletionStage<?>) value;
		}
	};
}
