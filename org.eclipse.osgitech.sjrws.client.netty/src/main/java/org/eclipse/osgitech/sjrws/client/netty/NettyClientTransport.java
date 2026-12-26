/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.netty;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.osgi.service.component.annotations.Component;

/** Uses Netty with one I/O thread for all connections of a client. */
@Component
public final class NettyClientTransport implements ClientTransport {

	@Override
	public String name() {
		return "netty";
	}

	@Override
	public Connector connect(ClientOptions options) {
		return new NettyConnector(options);
	}
}
