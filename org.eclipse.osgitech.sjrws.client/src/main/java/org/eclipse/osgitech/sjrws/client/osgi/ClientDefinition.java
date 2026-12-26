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

import org.eclipse.osgitech.sjrws.client.propertytypes.ClientWhiteboardConstants;
import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService.Properties;
import org.eclipse.osgitech.sjrws.spi.Settings;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;

/**
 * The configuration of a client.
 *
 * @param pid               {@code null} for the default client
 * @param settings          for the connections, can contain passwords
 * @param serviceProperties of the services of the client, contain the name
 * @param required          extensions which the client asks for. It is only available if there is one for each filter
 * @param graceSeconds      how long the removal of an extension waits for the requests which use it
 */
record ClientDefinition(String pid, String name, Map<String, Object> settings, Map<String, Object> serviceProperties,
		List<Filter> required, int graceSeconds) {

	static final int DEFAULT_GRACE_SECONDS = 5;

	/** @throws IllegalArgumentException if a value is not valid, the message is meant for the user */
	static ClientDefinition of(String pid, Map<String, Object> configuration) {
		Map<String, Object> settings = new HashMap<>(configuration);
		settings.keySet().removeIf(n -> !n.startsWith("sjrws."));
		List<Filter> required = new ArrayList<>();
		for (String filter : new Properties(configuration, 0, 0).texts(ClientWhiteboardConstants.EXTENSION_FILTERS)) {
			try {
				required.add(FrameworkUtil.createFilter(filter));
			} catch (InvalidSyntaxException e) {
				throw new IllegalArgumentException("the filter " + filter + " in " + ClientWhiteboardConstants.EXTENSION_FILTERS
						+ " is not valid: " + e.getMessage(), e);
			}
		}
		// the connections are created later, but a wrong value has to be reported now
		ClientOptions.of(settings, null, null, null, Runnable::run);
		long grace = new Settings(settings, "sjrws.client.").number("shutdown.timeout", DEFAULT_GRACE_SECONDS, 0, 3600);
		String name = name(pid, configuration);
		Map<String, Object> properties = WhiteboardService.publicProperties(configuration);
		properties.remove(ClientWhiteboardConstants.NAME);
		properties.put(ClientWhiteboardConstants.CLIENT_NAME, name);
		return new ClientDefinition(pid, name, Map.copyOf(settings), Map.copyOf(properties), required, (int) grace);
	}

	/** The name which is configured, or the part of the PID which distinguishes the configurations of a factory. */
	static String name(String pid, Map<String, Object> configuration) {
		Object name = configuration.get(ClientWhiteboardConstants.NAME);
		return name != null ? name.toString()
				: pid == null ? ClientWhiteboardConstants.DEFAULT_CLIENT : pid.substring(pid.lastIndexOf('~') + 1);
	}

	/** Without the settings, they can contain passwords. */
	@Override
	public String toString() {
		return "client \"" + name + '"' + (pid == null ? "" : " (" + pid + ')');
	}
}
