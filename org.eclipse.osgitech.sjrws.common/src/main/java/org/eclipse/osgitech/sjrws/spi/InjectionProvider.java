/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.spi;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Type;

/**
 * Provides the values for {@code jakarta.inject.Inject} in classes which are created by SJRWS. Register it like
 * any other provider. There can be one for each application, a feature is too late to register it.
 */
public interface InjectionProvider {

	/** A field, method or parameter which gets a value. Has to support concurrent requests. */
	@FunctionalInterface
	interface Injection {

		/**
		 * Gets the current value.
		 *
		 * @throws jakarta.ws.rs.WebApplicationException if there is none at the moment
		 */
		Lease acquire();
	}

	/** A value in use. */
	interface Lease {

		/** The value. */
		Object value();

		/** Called exactly once, when the value is not used any more. */
		void release();
	}

	/**
	 * Called once for each place when the application is set up.
	 *
	 * @param element     the field, method or parameter
	 * @param owner       the class which contains it
	 * @param type        the wanted type
	 * @param genericType the wanted type with its arguments
	 * @throws IllegalArgumentException if a value can never be provided. The application is not started then
	 */
	Injection resolve(AnnotatedElement element, Class<?> owner, Class<?> type, Type genericType);
}
