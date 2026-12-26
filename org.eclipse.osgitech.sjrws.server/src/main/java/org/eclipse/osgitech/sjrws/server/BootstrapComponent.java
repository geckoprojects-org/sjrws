/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import org.eclipse.osgitech.sjrws.common.SjrwsRuntimeDelegate;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferencePolicyOption;

import jakarta.ws.rs.SeBootstrap;

/** Makes {@link SeBootstrap} work in OSGi, with the best transport that is installed. */
@Component(service = {}, immediate = true)
public final class BootstrapComponent {

	@Activate
	public BootstrapComponent(@Reference(policyOption = ReferencePolicyOption.GREEDY) ServerTransport transport) {
		SjrwsRuntimeDelegate.setServerProvider(new Bootstrap(transport));
	}

	@Deactivate
	void deactivate() {
		SjrwsRuntimeDelegate.setServerProvider(null);
	}
}
