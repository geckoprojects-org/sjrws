/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.b;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.RuntimeType;

/** Exceptions for entities which cannot be read. */
final class Failures {

	private Failures() {
	}

	/** Only a server can blame the sender with a status. */
	static RuntimeException invalid(RuntimeType runtime, String message, Throwable cause) {
		return runtime == RuntimeType.SERVER ? new BadRequestException(message, cause) : new ProcessingException(message, cause);
	}
}
