/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.osgi;

import java.util.List;

import org.eclipse.osgitech.sjrws.client.runtime.ClientFailure;

/**
 * Why a client or an extension is not used.
 *
 * @param reason  one of the constants in {@link ClientFailure}
 * @param message for a person, completes the sentence "It is not available: ..."
 * @param filters requirements without an extension
 * @param cause   can be {@code null}
 */
record Failure(int reason, String message, List<String> filters, Throwable cause) {

	Failure(int reason, String message) {
		this(reason, message, List.of(), null);
	}

	/** Something that is missing often comes a moment later, everything else needs a person. */
	boolean isTemporary() {
		return reason == ClientFailure.REQUIRED_EXTENSIONS_UNAVAILABLE || reason == ClientFailure.REQUIRED_CLIENT_UNAVAILABLE;
	}

	boolean isSame(Failure other) {
		return other != null && reason == other.reason && message.equals(other.message);
	}
}
