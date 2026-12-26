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

import java.util.Map;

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
}
