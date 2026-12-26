/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.osgi;

import java.util.Hashtable;

import org.eclipse.osgitech.sjrws.client.SseSource;
import org.eclipse.osgitech.sjrws.client.Transports;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.eclipse.osgitech.sjrws.osgi.ServiceHolder;
import org.osgi.annotation.bundle.Capability;
import org.osgi.annotation.bundle.Header;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.service.jakartars.client.SseEventSourceFactory;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.sse.SseEventSource;

/** Registers the services of chapter 151.9 and uses the client transports of other bundles. */
@Header(name = Constants.BUNDLE_ACTIVATOR, value = "${@class}")
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"jakarta.ws.rs.client.ClientBuilder\"", uses = {
		ClientBuilder.class, SseEventSourceFactory.class })
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"jakarta.ws.rs.client.Client\"", uses = Client.class)
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.osgi.service.jakartars.client.SseEventSourceFactory\"", uses = SseEventSourceFactory.class)
public final class Activator implements BundleActivator {

	private static final class EventSources implements SseEventSourceFactory {

		@Override
		public SseEventSource.Builder newBuilder(WebTarget target) {
			return new SseSource.SourceBuilder().target(target);
		}

		@Override
		public SseEventSource newSource(WebTarget target) {
			return newBuilder(target).build();
		}
	}

	private ServiceHolder<ClientTransport> transports;
	private ClientWhiteboard whiteboard;

	@Override
	public void start(BundleContext context) {
		transports = new ServiceHolder<>(context, ClientTransport.class, Transports::set);
		transports.open();
		whiteboard = new ClientWhiteboard(context);
		whiteboard.start();
		context.registerService(SseEventSourceFactory.class, new EventSources(), new Hashtable<>());
	}

	@Override
	public void stop(BundleContext context) {
		// the framework unregisters the other service
		whiteboard.stop();
		transports.close();
		Transports.set(null);
	}
}
