/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.tests;

import java.util.Set;

import jakarta.ws.rs.core.Application;

/** Is copied into a bundle of its own, see {@link InjectTest}. */
public class BundleApplication extends Application {

	@Override
	public Set<Class<?>> getClasses() {
		return Set.of(BundleResource.class);
	}
}
