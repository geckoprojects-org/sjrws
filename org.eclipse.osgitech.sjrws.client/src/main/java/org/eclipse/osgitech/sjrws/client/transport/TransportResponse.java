/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.transport;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * A received response.
 *
 * @param headers names and values, the case of the names does not matter
 * @param body    never {@code null}, without any transfer encoding. Closing it releases the connection,
 *                and has to end a read which is blocked in another thread with an exception
 */
public record TransportResponse(int status, Map<String, List<String>> headers, InputStream body) {
}
