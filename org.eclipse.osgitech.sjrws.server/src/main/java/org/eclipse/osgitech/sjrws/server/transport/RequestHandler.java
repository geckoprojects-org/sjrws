/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.transport;

import org.osgi.annotation.versioning.ProviderType;

/** Processes the requests a transport receives. */
@ProviderType
public interface RequestHandler {

	/**
	 * Processes a request and completes its exchange. Blocks until the resource method returns, so it
	 * must not be called by an I/O thread but preferably by a virtual one. Never throws an exception.
	 */
	void handle(Exchange exchange);

	/**
	 * Ends the requests which wait for their response without a thread and the event streams, because
	 * the server stops: nothing else would ever end them. Waits until their responses are complete.
	 * {@link RequestLimiter#awaitIdle} calls it, other transports have to do it before they close the
	 * connections.
	 *
	 * @param timeoutMillis how long to wait at most, 0 to return at once
	 */
	default void endSuspended(long timeoutMillis) {
		// a handler without suspended requests
	}
}
