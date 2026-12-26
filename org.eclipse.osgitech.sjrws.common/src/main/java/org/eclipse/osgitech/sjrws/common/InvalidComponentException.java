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

/** A resource or provider which cannot be used, so that the others can be started without it. */
public final class InvalidComponentException extends IllegalArgumentException {

	private static final long serialVersionUID = 1L;

	private final transient Object component;

	/** @param component the instance of a provider or the model of a resource */
	public InvalidComponentException(Object component, Throwable cause) {
		super(cause.getMessage(), cause);
		this.component = component;
	}

	public Object component() {
		return component;
	}
}
