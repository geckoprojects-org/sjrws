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
}
