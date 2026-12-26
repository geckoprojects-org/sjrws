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

/** A client which can be used. */
public class ClientDTO extends DTO {

	/** The value of {@code osgi.jakartars.client.name}. */
	public String name;

	/** The id of the service {@code ClientBuilder}. */
	public long serviceId;

	/** The extensions of the client, best one first. */
	public ClientExtensionDTO[] extensionDTOs;
}
