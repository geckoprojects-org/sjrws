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
import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * A request to send.
 *
 * @param headers checked names and values. Those which only concern the connection are not contained,
 *                for example Host, Content-Length and Transfer-Encoding: the transport sets them
 * @param body    {@code null} if there is none. The transport has to close it in any case, and a
 *                failure while reading must terminate the request, so that it does not look complete.
 *                An entity which is complete in memory is a {@link java.io.ByteArrayInputStream}: it never
 *                blocks, and its {@code readAllBytes} and {@code transferTo} do not copy, so the bytes
 *                must not be changed
 * @param length  length of the body, -1 if it is not known
 */
public record TransportRequest(String method, URI uri, Map<String, List<String>> headers, InputStream body, long length) {
}
