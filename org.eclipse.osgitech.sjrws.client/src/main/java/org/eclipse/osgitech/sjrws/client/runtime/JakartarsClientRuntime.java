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

import org.osgi.annotation.versioning.ProviderType;

/**
 * Service with the state of all clients. Its property {@code service.changecount} changes with the
 * state. It follows the {@code JakartarsServiceRuntime} of the server side, but does not need it.
 */
@ProviderType
public interface JakartarsClientRuntime {

	/** @return a copy of the current state */
	ClientRuntimeDTO getRuntimeDTO();
}
