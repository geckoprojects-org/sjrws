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

import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.FeatureContext;

import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Component;

/**
 * Adds JSON entities as maps and lists. Servers and clients find this feature by themselves. In OSGi it is an
 * extension of all applications and clients.
 */
// extensions of the application have precedence
@Component(property = { "osgi.jakartars.extension:Boolean=true", "osgi.jakartars.name=sjrws.json.nano",
		"osgi.jakartars.application.select=(osgi.jakartars.name=*)", "osgi.jakartars.client.select=(osgi.jakartars.client.name=*)",
		Constants.SERVICE_RANKING + ":Integer=-1000" })
public final class NanoJsonFeature implements Feature {

	@Override
	public boolean configure(FeatureContext context) {
		// after the standard providers
		context.register(new NanoJsonProvider(context.getConfiguration().getRuntimeType()), Integer.MAX_VALUE);
		return true;
	}
}
