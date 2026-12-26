/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.whiteboard;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

/**
 * The configuration of the whiteboard.
 *
 * @param runtimeProperties properties for the runtime service, so that services can select a whiteboard
 * @param options           settings of the server
 * @param context           encoded path in front of the paths of all applications, "" for the root
 */
record Settings(Map<String, Object> runtimeProperties, ServerOptions options, String context) {

	/** Path in front of the paths of all applications. */
	static final String CONTEXT_PATH = "sjrws.context.path";

	/**
	 * @param configuration properties of the component
	 * @throws IllegalArgumentException if a value is not valid
	 */
	static Settings of(Map<String, Object> configuration) {
		Object context = configuration.get(CONTEXT_PATH);
		return new Settings(WhiteboardService.publicProperties(configuration), ServerOptions.of(configuration),
				context == null ? "" : ApplicationHandler.normalizeBase(context.toString()));
	}

	/** Whether a server with these settings does not have to be started again for the other ones. */
	boolean sameServer(Settings other) {
		return context.equals(other.context) && same(own(options.properties()), own(other.options.properties()));
	}

	/** Whether services which select the whiteboard see the same. */
	boolean sameRuntimeProperties(Settings other) {
		return same(runtimeProperties, other.runtimeProperties);
	}

	/**
	 * The server and its transport only read these, all others are for the runtime service or the
	 * framework. A transport in a Servlet Whiteboard passes the properties of that one on to its servlets.
	 */
	private static Map<String, Object> own(Map<String, Object> properties) {
		Map<String, Object> result = new HashMap<>();
		properties.forEach((name, value) -> {
			if (name.startsWith("sjrws.") || name.startsWith("osgi.http.whiteboard.")) {
				result.put(name, value);
			}
		});
		return result;
	}

	/** Values of a configuration can be arrays, which are only equal to themselves. */
	private static boolean same(Map<String, Object> first, Map<String, Object> second) {
		if (first.size() != second.size()) {
			return false;
		}
		for (Map.Entry<String, Object> entry : first.entrySet()) {
			if (!Objects.deepEquals(entry.getValue(), second.get(entry.getKey()))) {
				return false;
			}
		}
		return true;
	}
}
