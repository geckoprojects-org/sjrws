/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.nano;

import java.util.Hashtable;

import org.osgi.annotation.bundle.Header;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;

import jakarta.ws.rs.core.Feature;

/** Registers the feature as an extension of all applications and clients. */
@Header(name = Constants.BUNDLE_ACTIVATOR, value = "${@class}")
public final class Activator implements BundleActivator {

	private static final String ALL = "(osgi.jakartars.name=*)";

	@Override
	public void start(BundleContext context) {
		Hashtable<String, Object> properties = new Hashtable<>();
		properties.put("osgi.jakartars.extension", true);
		properties.put("osgi.jakartars.name", "sjrws.json.nano");
		properties.put("osgi.jakartars.application.select", ALL);
		properties.put("osgi.jakartars.client.select", ALL);
		// extensions of the application have precedence
		properties.put(Constants.SERVICE_RANKING, -1000);
		context.registerService(Feature.class, new NanoJsonFeature(), properties);
	}

	@Override
	public void stop(BundleContext context) {
		// the framework unregisters the service
	}
}
