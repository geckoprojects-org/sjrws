/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.propertytypes;

/**
 * Service properties for the client side of the whiteboard. They follow the names of the OSGi
 * specification, but are not part of it.
 */
public final class ClientWhiteboardConstants {

	/**
	 * Service property of an extension with filters for the clients to which it is added, of the type
	 * {@code String+}. One of them has to match. A filter is matched against the service properties of the clients, usually
	 * {@code (osgi.jakartars.name=<name>)}. An extension without this property is not added, unless a
	 * client asks for it.
	 * <p>
	 * It is independent of {@code osgi.jakartars.extension}: an extension with both properties is used
	 * by applications and clients, with only this one just by clients.
	 */
	public static final String CLIENT_SELECT = "osgi.jakartars.client.select";

	/** The name of the client which exists without a configuration. */
	public static final String DEFAULT_CLIENT = ".default";

	/** Factory PID, each configuration creates a client: {@code org.eclipse.osgitech.sjrws.client~<name>}. */
	public static final String PID = "org.eclipse.osgitech.sjrws.client";

	private ClientWhiteboardConstants() {
	}
}
