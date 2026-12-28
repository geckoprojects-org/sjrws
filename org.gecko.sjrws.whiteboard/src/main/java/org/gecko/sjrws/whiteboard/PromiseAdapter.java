/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.whiteboard;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.gecko.sjrws.server.AsyncReturnAdapter;
import org.osgi.util.promise.Promise;

/** Lets resource methods return an OSGi Promise, chapter 151.4.1. */
final class PromiseAdapter implements AsyncReturnAdapter {

	@Override
	public boolean supports(Class<?> type) {
		return Promise.class.isAssignableFrom(type);
	}

	@Override
	public CompletionStage<?> toCompletionStage(Object value) {
		CompletableFuture<Object> result = new CompletableFuture<>();
		((Promise<?>) value).onSuccess(result::complete).onFailure(result::completeExceptionally);
		return result;
	}
}
