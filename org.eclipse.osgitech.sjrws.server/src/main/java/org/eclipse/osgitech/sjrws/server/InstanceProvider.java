/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

/** Provides the instance of a resource class for a request, for example from an OSGi service. */
public interface InstanceProvider {

	/** The instance or {@code null} if it is no longer available. */
	Object get();

	/** Called with the instance when the response is complete. */
	void release(Object instance);

	/** Tells whether the instances must not be used any more, not even by running requests. */
	default boolean gone() {
		return false;
	}

	/**
	 * Tells whether several requests use the same instance at the same time. Then only {@code @Context}
	 * members are injected, but no parameters of a request.
	 */
	default boolean isShared() {
		return false;
	}

	/** An instance which is used for all requests. */
	static InstanceProvider singleton(Object instance) {
		return new InstanceProvider() {

			@Override
			public Object get() {
				return instance;
			}

			@Override
			public void release(Object released) {
				// lives as long as the application
			}

			@Override
			public boolean isShared() {
				return true;
			}
		};
	}
}
