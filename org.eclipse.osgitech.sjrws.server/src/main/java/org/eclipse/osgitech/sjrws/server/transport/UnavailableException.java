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

import java.io.IOException;

/**
 * A server cannot be started with these options in the present environment of the transport, for
 * example because the server it adds itself to does not exist yet. Trying again only makes sense when
 * the options change or the transport announces a change: in OSGi it modifies the properties of its
 * service then.
 */
public class UnavailableException extends IOException {

	private static final long serialVersionUID = 1L;

	/** @param message cause, consequence and remedy, it is logged as it is */
	public UnavailableException(String message) {
		super(message);
	}
}
