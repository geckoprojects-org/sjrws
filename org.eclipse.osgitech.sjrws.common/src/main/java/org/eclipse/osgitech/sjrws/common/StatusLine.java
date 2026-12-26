/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.Response.Status.Family;
import jakarta.ws.rs.core.Response.StatusType;

/** Status with a code or reason phrase which is not part of {@link Status}. */
public record StatusLine(int code, String reason) implements StatusType {

	public static StatusType of(int code) {
		Status status = Status.fromStatusCode(code);
		return status == null ? new StatusLine(code, "") : status;
	}

	@Override
	public int getStatusCode() {
		return code;
	}

	@Override
	public Family getFamily() {
		return Family.familyOf(code);
	}

	@Override
	public String getReasonPhrase() {
		return reason;
	}
}
