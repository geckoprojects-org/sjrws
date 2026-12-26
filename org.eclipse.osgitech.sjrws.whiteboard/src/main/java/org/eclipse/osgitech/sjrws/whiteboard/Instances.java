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

import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.eclipse.osgitech.sjrws.server.InstanceProvider;

/** Provides requests with the instances of a resource service. */
record Instances(WhiteboardService service) implements InstanceProvider {

	@Override
	public Object get() {
		return service.get();
	}

	@Override
	public void release(Object instance) {
		service.release(instance);
	}

	@Override
	public boolean isShared() {
		return !service.isPrototype();
	}

	@Override
	public boolean gone() {
		return service.gone();
	}
}
