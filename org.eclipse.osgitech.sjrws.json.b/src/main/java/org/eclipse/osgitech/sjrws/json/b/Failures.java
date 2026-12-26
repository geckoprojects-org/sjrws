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

import java.io.IOException;
import java.nio.charset.CharacterCodingException;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.WebApplicationException;

/** Exceptions for entities which cannot be read. */
final class Failures {

	private Failures() {
	}

	/**
	 * Only a server can blame the sender with a status.
	 *
	 * @return the exception to throw; the one of the stream itself if that was the cause, for example 413 for an entity
	 *         which is too large, because the JSON libraries wrap it
	 */
	static RuntimeException invalid(RuntimeType runtime, String message, Throwable cause) {
		Throwable nested = cause;
		for (int i = 0; nested != null && i < 10; i++, nested = nested.getCause()) {
			if (nested instanceof WebApplicationException web) {
				return web;
			}
		}
		return runtime == RuntimeType.SERVER ? new BadRequestException(message, cause) : new ProcessingException(message, cause);
	}

	/** @return the failure of the stream which the JSON libraries wrapped, or {@code null} */
	static IOException io(Throwable cause) {
		Throwable nested = cause;
		for (int i = 0; nested != null && i < 10; i++, nested = nested.getCause()) {
			// malformed characters are the fault of the sender, not of the connection
			if (nested instanceof IOException io && !(nested instanceof CharacterCodingException)) {
				return io;
			}
		}
		return null;
	}
}
