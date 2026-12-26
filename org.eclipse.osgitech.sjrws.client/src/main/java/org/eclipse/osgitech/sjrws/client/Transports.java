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

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.WeakHashMap;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;

/** Finds the {@link ClientTransport} for a client. */
public final class Transports {

	/** Used if there are several and none is chosen. */
	private static final String DEFAULT = "jdk";

	/** Best one first. {@code null} until it is needed, in OSGi it is always set. */
	private static volatile List<ClientTransport> available;

	/** Those who may use a transport. Weak, because a client which is not closed must not stay in memory. */
	private static final Set<Connections> USERS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

	private Transports() {
	}

	/**
	 * Replaces the transports. All connections of those which are missing now are closed when the
	 * method returns.
	 *
	 * @param transports best one first, {@code null} to search them with the {@link ServiceLoader}
	 */
	public static void set(List<ClientTransport> transports) {
		available = transports == null ? null : List.copyOf(transports);
		List<Connections> users;
		synchronized (USERS) {
			users = List.copyOf(USERS);
		}
		users.forEach(Connections::closeUnusable);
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

	/**
	 * Explains why the transport for a client is not available.
	 *
	 * @param settings of the client
	 * @return {@code null} if it is available
	 */
	public static String problem(Map<String, Object> settings) {
		String name = name(settings);
		if (find(name) != null) {
			return null;
		}
		if (name == null) {
			return "there is no client transport. Install one, for example org.eclipse.osgitech.sjrws.client.jdk";
		}
		List<String> names = all().stream().map(ClientTransport::name).toList();
		return "the client transport \"" + name + "\" is not available. "
				+ (names.isEmpty() ? "There is none at all" : "Available: " + String.join(", ", names)) + ". Install it or change "
				+ ClientOptions.TRANSPORT;
	}

	private static String name(Map<String, Object> settings) {
		Object name = settings.get(ClientOptions.TRANSPORT);
		return name == null ? null : name.toString();
	}

	private static ClientTransport find(String name) {
		List<ClientTransport> all = all();
		for (ClientTransport transport : all) {
			if (transport.name().equals(name == null ? DEFAULT : name)) {
				return transport;
			}
		}
		return name != null || all.isEmpty() ? null : all.get(0);
	}

	/** @throws IllegalStateException if the transport is not available, there is no silent replacement */
	static ClientTransport use(Map<String, Object> settings, Connections user) {
		// first, so that the user is asked to close its connections if the transport disappears right now
		USERS.add(user);
		ClientTransport result = find(name(settings));
		if (result == null) {
			USERS.remove(user);
			throw new IllegalStateException("The client cannot be used: " + problem(settings));
		}
		return result;
	}

	static void release(Connections user) {
		USERS.remove(user);
	}

	/** Tells whether a transport can still be used, in OSGi it can disappear at any time. */
	static boolean usable(ClientTransport transport) {
		return all().contains(transport);
	}
}
