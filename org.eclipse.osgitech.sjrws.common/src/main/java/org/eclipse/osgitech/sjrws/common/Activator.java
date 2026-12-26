/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import org.osgi.annotation.bundle.Header;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;

import jakarta.ws.rs.ext.RuntimeDelegate;

/**
 * Hands the runtime delegate to the API. The API searches it with the service loader, which does
 * not work across bundles, so this replaces a service loader mediator.
 */
@Header(name = Constants.BUNDLE_ACTIVATOR, value = "${@class}")
public final class Activator implements BundleActivator {

	private final RuntimeDelegate delegate = new SjrwsRuntimeDelegate();

	@Override
	public void start(BundleContext context) {
		RuntimeDelegate.setInstance(delegate);
	}

	@Override
	public void stop(BundleContext context) {
		if (RuntimeDelegate.getInstance() == delegate) {
			RuntimeDelegate.setInstance(null);
		}
	}
}
