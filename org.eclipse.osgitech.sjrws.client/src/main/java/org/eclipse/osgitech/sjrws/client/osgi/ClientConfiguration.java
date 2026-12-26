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

import java.util.Map;

import org.eclipse.osgitech.sjrws.client.propertytypes.ClientWhiteboardConstants;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;

/**
 * Tells the {@link ClientWhiteboard} about the configuration of one client. It must not be a service,
 * because its properties would be published and can contain passwords.
 */
@Component(service = {}, immediate = true, configurationPid = ClientWhiteboardConstants.PID, configurationPolicy = ConfigurationPolicy.REQUIRE)
public final class ClientConfiguration {

	private final ClientWhiteboard whiteboard;
	private final String pid;

	@Activate
	public ClientConfiguration(@Reference ClientWhiteboard whiteboard, Map<String, Object> properties) {
		this.whiteboard = whiteboard;
		this.pid = String.valueOf(properties.get(Constants.SERVICE_PID));
		modified(properties);
	}

	@Modified
	void modified(Map<String, Object> properties) {
		whiteboard.configure(pid, Map.copyOf(properties));
	}

	@Deactivate
	void deactivate() {
		whiteboard.configure(pid, null);
	}
}
