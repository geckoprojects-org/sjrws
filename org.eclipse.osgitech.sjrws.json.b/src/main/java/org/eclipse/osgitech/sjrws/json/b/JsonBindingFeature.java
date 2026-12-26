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

/**
 * Adds JSON-B and JSON-P entities. Servers without OSGi find this feature by themselves. Clients without OSGi need
 * {@code register(JsonBindingFeature.class)}. In OSGi it is an extension of all applications and clients.
 */
public final class JsonBindingFeature implements Feature {

	@Override
	public boolean configure(FeatureContext context) {
		RuntimeType runtime = context.getConfiguration().getRuntimeType();
		context.register(new JsonBindingProvider(runtime));
		context.register(new JsonValueProvider(runtime));
		return true;
	}
}
