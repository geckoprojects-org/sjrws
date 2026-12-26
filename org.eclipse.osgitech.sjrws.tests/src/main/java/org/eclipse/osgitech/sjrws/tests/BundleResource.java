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

import java.util.function.Supplier;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;

/** Is copied into a bundle of its own, see {@link InjectTest}. */
@Path("value")
public class BundleResource {

	@Inject
	@Named("(test=inject)")
	Supplier<String> service;

	@GET
	public String get() {
		return service.get();
	}
}
