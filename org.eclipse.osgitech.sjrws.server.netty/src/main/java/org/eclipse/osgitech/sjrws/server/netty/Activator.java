/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.netty;

import java.util.Hashtable;

import org.eclipse.osgitech.sjrws.common.SjrwsRuntimeDelegate;
import org.eclipse.osgitech.sjrws.server.Bootstrap;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.osgi.annotation.bundle.Capability;
import org.osgi.annotation.bundle.Header;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;

/** Registers the transport as a service. */
@Header(name = Constants.BUNDLE_ACTIVATOR, value = "${@class}")
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.eclipse.osgitech.sjrws.server.transport.ServerTransport\"", uses = ServerTransport.class)
public final class Activator implements BundleActivator {

	@Override
	public void start(BundleContext context) {
		NettyTransport transport = new NettyTransport();
		SjrwsRuntimeDelegate.setServerProvider(new Bootstrap(transport));
		context.registerService(ServerTransport.class, transport, new Hashtable<>());
	}

	@Override
	public void stop(BundleContext context) {
		SjrwsRuntimeDelegate.setServerProvider(null);
	}
}
