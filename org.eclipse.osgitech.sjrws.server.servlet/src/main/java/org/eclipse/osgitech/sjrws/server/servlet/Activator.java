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
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.osgi.annotation.bundle.Capability;
import org.osgi.annotation.bundle.Header;
import org.osgi.annotation.bundle.Requirement;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.util.tracker.ServiceTracker;
import org.osgi.util.tracker.ServiceTrackerCustomizer;

/** Registers a transport for each Servlet Whiteboard, as long as it exists. */
@Header(name = Constants.BUNDLE_ACTIVATOR, value = "${@class}")
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.eclipse.osgitech.sjrws.server.transport.ServerTransport\"", uses = ServerTransport.class)
@Requirement(namespace = "osgi.implementation", name = "osgi.http", version = "2.0")
public final class Activator implements BundleActivator {

	private static final String RUNTIME = "org.osgi.service.servlet.runtime.HttpServiceRuntime";
	private static final String ENDPOINT = "osgi.http.endpoint";

	private static final class Runtimes implements ServiceTrackerCustomizer<Object, ServiceRegistration<ServerTransport>> {

		private final BundleContext context;

		Runtimes(BundleContext context) {
			this.context = context;
		}

		@Override
		public ServiceRegistration<ServerTransport> addingService(ServiceReference<Object> reference) {
			List<URI> endpoints = endpoints(reference.getProperty(ENDPOINT));
			// a server without an address is not started yet
			return endpoints.isEmpty() ? null
					: context.registerService(ServerTransport.class, new WhiteboardTransport(context, endpoints), new Hashtable<>());
		}

		@Override
		public void modifiedService(ServiceReference<Object> reference, ServiceRegistration<ServerTransport> registration) {
			// other changes than the address are frequent and of no interest here
		}

		@Override
		public void removedService(ServiceReference<Object> reference, ServiceRegistration<ServerTransport> registration) {
			try {
				registration.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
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
					.sorted(Comparator.comparingInt(Runtimes::rank)).toList();
		}

		/** Names and IPv4 addresses are easier to use than IPv6 addresses. */
		private static int rank(URI endpoint) {
			String host = endpoint.getHost();
			return "localhost".equals(host) ? 0 : host != null && host.startsWith("[") ? 2 : 1;
		}
	}

	private ServiceTracker<Object, ServiceRegistration<ServerTransport>> runtimes;

	@Override
	public void start(BundleContext context) {
		runtimes = new ServiceTracker<>(context, RUNTIME, new Runtimes(context));
		runtimes.open();
	}

	@Override
	public void stop(BundleContext context) {
		runtimes.close();
	}
}
