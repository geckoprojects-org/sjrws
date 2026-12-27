/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.servlet;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.osgi.annotation.bundle.Capability;
import org.osgi.annotation.bundle.Requirement;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.Filter;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.AnyService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Registers the transport as long as there is a Servlet Whiteboard, and knows all of them. A REST
 * whiteboard selects its ones with {@code osgi.http.whiteboard.target}, so one transport serves any
 * number of REST whiteboards on different HTTP runtimes.
 */
@Component(service = {}, immediate = true)
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.eclipse.osgitech.sjrws.server.transport.ServerTransport\"", uses = ServerTransport.class)
@Requirement(namespace = "osgi.implementation", name = "osgi.http", version = "2.0")
public final class WhiteboardTransports {

	private static final String RUNTIME = "(objectClass=org.osgi.service.servlet.runtime.HttpServiceRuntime)";
	private static final String ENDPOINT = "osgi.http.endpoint";

	/** Counts the changes of the HTTP runtimes. A change of this property tells the users of the transport to look again. */
	static final String CHANGES = "sjrws.servlet.runtimes.changecount";

	private final BundleContext context;
	/** The HTTP runtimes with their properties as they were seen last. Guarded by this, like the two below. */
	private final Map<ServiceReference<?>, Map<String, Object>> runtimes = new HashMap<>();
	private long changes;
	/**
	 * The paths which the containers have told for the servlets of one configuration, the last one is
	 * in use. All of them are kept until the runtimes change, so that containers with different paths
	 * cannot make the whiteboard start again and again.
	 */
	private final Map<String, Set<String>> outerPaths = new HashMap<>();
	private ServiceRegistration<ServerTransport> registration;

	@Activate
	public WhiteboardTransports(BundleContext context) {
		this.context = context;
	}

	/** Called when the runtimes which already exist are bound. */
	@Activate
	void start() {
		long before;
		synchronized (this) {
			before = changes;
		}
		// without the lock, because that calls the whiteboard
		ServiceRegistration<ServerTransport> own = context.registerService(ServerTransport.class,
				new WhiteboardTransport(context, this), properties(before));
		boolean changed;
		synchronized (this) {
			registration = own;
			changed = changes != before;
		}
		if (changed) {
			announce();
		}
	}

	@Deactivate
	void stop() {
		ServiceRegistration<ServerTransport> own;
		synchronized (this) {
			own = registration;
			registration = null;
		}
		if (own != null) {
			try {
				own.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
			}
		}
	}

	/** The service itself is not needed, so its interface does not have to be available here. */
	@Reference(service = AnyService.class, target = RUNTIME, cardinality = ReferenceCardinality.AT_LEAST_ONE, policy = ReferencePolicy.DYNAMIC)
	void bindRuntime(ServiceReference<?> reference) {
		update(reference, properties(reference));
	}

	/** The properties change with every servlet, which is of no interest here: only the count of these changes is left out. */
	void updatedRuntime(ServiceReference<?> reference) {
		update(reference, properties(reference));
	}

	void unbindRuntime(ServiceReference<?> reference) {
		update(reference, null);
	}

	private static Map<String, Object> properties(ServiceReference<?> reference) {
		Map<String, Object> result = new HashMap<>();
		for (String name : reference.getPropertyKeys()) {
			if (!name.equals(Constants.SERVICE_CHANGECOUNT)) {
				result.put(name, reference.getProperty(name));
			}
		}
		return result;
	}

	private static Hashtable<String, Object> properties(long count) {
		Hashtable<String, Object> result = new Hashtable<>();
		result.put(CHANGES, count);
		return result;
	}

	/** @param seen {@code null} for a runtime which is gone */
	private void update(ServiceReference<?> reference, Map<String, Object> seen) {
		synchronized (this) {
			Map<String, Object> previous = seen == null ? runtimes.remove(reference) : runtimes.put(reference, seen);
			if (same(previous, seen)) {
				return;
			}
			outerPaths.clear();
			changes++;
		}
		announce();
	}

	/** @return the path which the container has told for servlets with this key, {@code null} if it has not yet */
	synchronized String outerPath(String key) {
		Set<String> seen = outerPaths.get(key);
		return seen == null ? null : List.copyOf(seen).getLast();
	}

	/**
	 * Remembers the path which a container has in front of the servlets and tells the whiteboards.
	 *
	 * @return whether it is used from now on, {@code false} if it contradicts what another container has told
	 */
	boolean learnOuterPath(String key, String path) {
		synchronized (this) {
			if (!outerPaths.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(path)) {
				return false;
			}
			changes++;
		}
		announce();
		return true;
	}

	/** Values can be arrays, which are only equal to themselves. */
	private static boolean same(Map<String, Object> first, Map<String, Object> second) {
		if (first == null || second == null || first.size() != second.size()) {
			return first == second;
		}
		for (Map.Entry<String, Object> entry : first.entrySet()) {
			if (!Objects.deepEquals(entry.getValue(), second.get(entry.getKey()))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Tells the REST whiteboards that their HTTP runtimes or the addresses of these may have changed.
	 * Without the lock, because the event calls them. Two threads can overtake each other here, which
	 * does no harm: the value only has to change, the whiteboards read the present state.
	 */
	private void announce() {
		ServiceRegistration<ServerTransport> own;
		long count;
		synchronized (this) {
			own = registration;
			count = changes;
		}
		if (own != null) {
			try {
				own.setProperties(properties(count));
			} catch (IllegalStateException e) {
				// unregistered in the meantime
			}
		}
	}

	/**
	 * The addresses of the HTTP runtimes which a servlet with this target is registered with, those of
	 * the runtime with the highest ranking first.
	 *
	 * @param target {@code null} for all runtimes
	 */
	/** Whether there is an HTTP runtime for the servlets, with or without an address. */
	boolean selects(Filter target) {
		List<ServiceReference<?>> all;
		synchronized (this) {
			all = new ArrayList<>(runtimes.keySet());
		}
		return all.stream().anyMatch(r -> target == null || target.match(r));
	}

	List<URI> endpoints(Filter target) {
		List<ServiceReference<?>> selected = new ArrayList<>();
		synchronized (this) {
			selected.addAll(runtimes.keySet());
		}
		selected.removeIf(r -> target != null && !target.match(r));
		selected.sort(Comparator.reverseOrder());
		Set<URI> result = new LinkedHashSet<>();
		for (ServiceReference<?> reference : selected) {
			result.addAll(endpoints(reference.getProperty(ENDPOINT)));
		}
		return List.copyOf(result);
	}

	private static List<URI> endpoints(Object value) {
		Stream<?> values = switch (value) {
		case String[] array -> Stream.of(array);
		case Collection<?> collection -> collection.stream();
		case null -> Stream.of();
		default -> Stream.of(value);
		};
		return values.map(Object::toString).filter(v -> v.contains("://"))
				// the zone of an IPv6 address is only valid on this computer
				.map(v -> v.replaceFirst("%[^\\]/]*\\]", "]")).filter(v -> !v.contains("://[fe80:")).distinct().map(URI::create)
				.sorted(Comparator.comparingInt(WhiteboardTransports::rank)).toList();
	}

	/** Names and IPv4 addresses are easier to use than IPv6 addresses. */
	private static int rank(URI endpoint) {
		String host = endpoint.getHost();
		return "localhost".equals(host) ? 0 : host != null && host.startsWith("[") ? 2 : 1;
	}
}
