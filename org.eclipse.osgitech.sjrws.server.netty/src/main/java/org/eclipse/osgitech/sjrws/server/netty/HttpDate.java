/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.netty;

import java.util.Date;

import org.eclipse.osgitech.sjrws.common.HeaderDelegates;

/** The value of the Date header, which a server with a clock has to send. Formatted once a second. */
final class HttpDate {

	private record Formatted(long second, String text) {
	}

	private static volatile Formatted last = new Formatted(-1, "");

	private HttpDate() {
	}

	static String now() {
		long second = System.currentTimeMillis() / 1000;
		Formatted current = last;
		if (current.second() != second) {
			current = new Formatted(second, HeaderDelegates.formatDate(new Date(second * 1000)));
			last = current;
		}
		return current.text();
	}
}
