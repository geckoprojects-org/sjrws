/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.b;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.FeatureContext;

import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;

/**
 * Adds JSON-B and JSON-P entities. Servers and clients find this feature by themselves. In OSGi it is an
 * extension of all applications and clients.
 */
// extensions of the application have precedence
@Component(property = { "osgi.jakartars.extension:Boolean=true", "osgi.jakartars.name=sjrws.json.b",
		"osgi.jakartars.application.select=(osgi.jakartars.name=*)", "osgi.jakartars.client.select=(osgi.jakartars.client.name=*)",
		Constants.SERVICE_RANKING + ":Integer=-1000" })
public final class JsonBindingFeature implements Feature {

	/** Belongs to this feature: without OSGi it goes away with the client or server, in OSGi with the component. */
	private final Implementations implementations = new Implementations();
	private Runnable watch;

	@Activate
	void activate() {
		watch = ImplementationWatch.start(implementations);
	}

	@Deactivate
	void deactivate() {
		watch.run();
		implementations.release();
	}

	@Override
	public boolean configure(FeatureContext context) {
		RuntimeType runtime = context.getConfiguration().getRuntimeType();
		// after the standard providers
		context.register(new JsonValueProvider(runtime, implementations), Integer.MAX_VALUE);
		context.register(new JsonBindingProvider(runtime, implementations), Integer.MAX_VALUE);
		return true;
	}
}
