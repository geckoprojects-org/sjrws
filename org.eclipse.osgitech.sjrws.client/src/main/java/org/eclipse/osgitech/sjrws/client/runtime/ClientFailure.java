/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.runtime;

/** Reasons for failures. Those below 100 have the same meaning as on the server side of the specification. */
public final class ClientFailure {

	/** The service exists, but its instance cannot be obtained. */
	public static final int SERVICE_NOT_GETTABLE = 2;

	/** The configuration or the service is not valid. */
	public static final int VALIDATION_FAILED = 3;

	/** An extension which is required is missing. */
	public static final int REQUIRED_EXTENSIONS_UNAVAILABLE = 5;

	/** The name is already used by another client. */
	public static final int DUPLICATE_NAME = 6;

	/** The service has no type which can extend a client. */
	public static final int NOT_AN_EXTENSION_TYPE = 4;

	/** There is no transport, or not the one which is configured. */
	public static final int TRANSPORT_UNAVAILABLE = 100;

	/** No client matches the filters of the extension. */
	public static final int REQUIRED_CLIENT_UNAVAILABLE = 101;

	private ClientFailure() {
	}
}
