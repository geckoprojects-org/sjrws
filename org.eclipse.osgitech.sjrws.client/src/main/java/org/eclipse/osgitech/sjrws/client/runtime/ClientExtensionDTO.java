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

import org.osgi.dto.DTO;

/** An extension of a client. */
public class ClientExtensionDTO extends DTO {

	/** The value of {@code osgi.jakartars.name}, or {@code null}. */
	public String name;

	/** The id of the service. */
	public long serviceId;

	/** The types under which the extension is used. */
	public String[] extensionTypes;
}
