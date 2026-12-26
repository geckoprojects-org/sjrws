/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.tck.rest;

import org.jboss.arquillian.container.spi.client.container.ContainerConfiguration;

/** The port is a system property, because the TCK uses it, too. */
public class SjrwsContainerConfiguration implements ContainerConfiguration {

	@Override
	public void validate() {
		// nothing to configure
	}
}
