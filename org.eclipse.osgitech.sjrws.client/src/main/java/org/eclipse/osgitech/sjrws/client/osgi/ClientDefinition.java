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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.osgitech.sjrws.osgi.ConfigurationListener;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService.Properties;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

/**
 * The configuration of a client.
 *
 * @param settings          for the connections, can contain passwords
 * @param serviceProperties of the services of the client, contain the name
 * @param required          extensions which the client asks for. It is only available if there is one for each filter
 */
record ClientDefinition(Map<String, Object> settings, Map<String, Object> serviceProperties, List<Filter> required) {

	/** @throws IllegalArgumentException if a filter is not valid */
	static ClientDefinition of(String name, Map<String, Object> configuration) {
		Map<String, Object> settings = new HashMap<>(configuration);
		settings.keySet().removeIf(n -> !n.startsWith("sjrws."));
		Map<String, Object> properties = ConfigurationListener.publicProperties(configuration);
		properties.put(JakartarsWhiteboardConstants.JAKARTA_RS_NAME, name);
		List<Filter> required = new ArrayList<>();
		for (String filter : new Properties(properties, 0, 0).texts(JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION_SELECT)) {
			try {
				required.add(FrameworkUtil.createFilter(filter));
			} catch (InvalidSyntaxException e) {
				throw new IllegalArgumentException("Client " + name + ": the filter " + filter + " is not valid", e);
			}
		}
		return new ClientDefinition(Map.copyOf(settings), Map.copyOf(properties), required);
	}

	/** The name which is configured, or the part of the PID which distinguishes the configurations of a factory. */
	static String name(String pid, Map<String, Object> configuration) {
		Object name = configuration.get(JakartarsWhiteboardConstants.JAKARTA_RS_NAME);
		return name == null ? pid.substring(pid.lastIndexOf('~') + 1) : name.toString();
	}

	/** Without the settings, they can contain passwords. */
	@Override
	public String toString() {
		return "ClientDefinition" + serviceProperties;
	}
}
