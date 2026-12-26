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
import org.osgi.framework.dto.ServiceReferenceDTO;

/** The state of all clients. */
public class ClientRuntimeDTO extends DTO {

	/** The service which this state comes from. */
	public ServiceReferenceDTO serviceDTO;

	/** The clients which can be used. */
	public ClientDTO[] clientDTOs;

	/** The clients which cannot be used. */
	public FailedClientDTO[] failedClientDTOs;

	/** Extensions which select clients and are not used, or are not used by all of them. */
	public FailedClientExtensionDTO[] failedExtensionDTOs;
}
