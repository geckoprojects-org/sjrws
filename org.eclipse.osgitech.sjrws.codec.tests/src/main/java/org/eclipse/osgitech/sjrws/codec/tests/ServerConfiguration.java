/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.codec.tests;

import java.io.IOException;
import java.util.Dictionary;
import java.util.Hashtable;

import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/** Starts the server with any free port, there is none without a configuration. */
@Component(service = {}, immediate = true)
public final class ServerConfiguration {

	@Activate
	public ServerConfiguration(@Reference ConfigurationAdmin configurations) throws IOException {
		Dictionary<String, Object> properties = new Hashtable<>();
		properties.put("sjrws.port", 0);
		configurations.getConfiguration("org.eclipse.osgitech.sjrws.whiteboard", "?").update(properties);
	}
}
