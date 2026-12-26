/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;

import java.util.List;
import java.util.ServiceLoader;

import org.eclipse.osgitech.sjrws.client.jdk.JdkClientTransport;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;

/** Finds the {@link ClientTransport} for a client. */
public final class Transports {

	private static final ClientTransport JDK = new JdkClientTransport();

	/** Best one first. {@code null} until it is needed, in OSGi it is always set by the activator. */
	private static volatile List<ClientTransport> available;

	private Transports() {
	}

	/** @param transports best one first, {@code null} to search them with the {@link ServiceLoader} */
	public static void set(List<ClientTransport> transports) {
		available = transports == null ? null : List.copyOf(transports);
	}

	private static List<ClientTransport> all() {
		List<ClientTransport> result = available;
		if (result == null) {
			result = ServiceLoader.load(ClientTransport.class, Transports.class.getClassLoader()).stream()
					.map(ServiceLoader.Provider::get).toList();
			available = result;
		}
		return result;
	}

	/** @param name {@code null} for the best one */
	static ClientTransport find(String name) {
		for (ClientTransport transport : all()) {
			if (name == null || name.equals(transport.name())) {
				return transport;
			}
		}
		if (name == null || name.equals(JDK.name())) {
			return JDK;
		}
		throw new IllegalStateException("The client transport " + name + " is not available");
	}

	/** Tells whether a transport can still be used, in OSGi it can disappear at any time. */
	static boolean usable(ClientTransport transport) {
		return transport == JDK || all().contains(transport);
	}
}
