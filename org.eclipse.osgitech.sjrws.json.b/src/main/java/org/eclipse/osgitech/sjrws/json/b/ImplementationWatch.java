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

import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.SynchronousBundleListener;

/**
 * Releases the implementations when a bundle goes away or is replaced, because it can be the one which provides JSON-B or
 * JSON-P: its class loader must not be kept, and its successor has to be used. Only loaded in OSGi.
 */
final class ImplementationWatch implements SynchronousBundleListener {

	private final Implementations implementations;
	private final BundleContext context;

	private ImplementationWatch(Implementations implementations, BundleContext context) {
		this.implementations = implementations;
		this.context = context;
	}

	/** @return stops the watch */
	static Runnable start(Implementations implementations) {
		ImplementationWatch watch = new ImplementationWatch(implementations,
				FrameworkUtil.getBundle(ImplementationWatch.class).getBundleContext());
		watch.context.addBundleListener(watch);
		return watch::stop;
	}

	private void stop() {
		try {
			context.removeBundleListener(this);
		} catch (IllegalStateException e) {
			// the bundle is stopped, the framework removed the listener
		}
	}

	@Override
	public void bundleChanged(BundleEvent event) {
		switch (event.getType()) {
		// such events are rare, so there is no need to find out which bundle the implementations come from
		case BundleEvent.STOPPED, BundleEvent.UPDATED, BundleEvent.UNRESOLVED, BundleEvent.UNINSTALLED -> implementations.release();
		default -> {
			// not relevant
		}
		}
	}
}
