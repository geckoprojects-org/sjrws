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
import java.util.Collection;
import java.util.Comparator;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.osgi.annotation.bundle.Capability;
import org.osgi.annotation.bundle.Requirement;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.AnyService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/** Registers a transport for each Servlet Whiteboard, as long as it exists. */
@Component(service = {}, immediate = true)
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.eclipse.osgitech.sjrws.server.transport.ServerTransport\"", uses = ServerTransport.class)
@Requirement(namespace = "osgi.implementation", name = "osgi.http", version = "2.0")
public final class WhiteboardTransports {

	private static final String RUNTIME = "(objectClass=org.osgi.service.servlet.runtime.HttpServiceRuntime)";
	private static final String ENDPOINT = "osgi.http.endpoint";

	private final BundleContext context;
	private final Map<ServiceReference<?>, ServiceRegistration<ServerTransport>> transports = new ConcurrentHashMap<>();

	@Activate
	public WhiteboardTransports(BundleContext context) {
		this.context = context;
	}

	/** The service itself is not needed, so its interface does not have to be available here. */
	@Reference(service = AnyService.class, target = RUNTIME, cardinality = ReferenceCardinality.AT_LEAST_ONE, policy = ReferencePolicy.DYNAMIC)
	synchronized void bindRuntime(ServiceReference<?> reference) {
		List<URI> endpoints = endpoints(reference.getProperty(ENDPOINT));
		// a server without an address is not started yet
		if (!endpoints.isEmpty() && !transports.containsKey(reference)) {
			transports.put(reference,
					context.registerService(ServerTransport.class, new WhiteboardTransport(context, endpoints), new Hashtable<>()));
		}
	}

	/** Other changes than the first address are frequent and of no interest here. */
	void updatedRuntime(ServiceReference<?> reference) {
		bindRuntime(reference);
	}

	void unbindRuntime(ServiceReference<?> reference) {
		ServiceRegistration<ServerTransport> registration = transports.remove(reference);
		if (registration != null) {
			try {
				registration.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
			}
		}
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
