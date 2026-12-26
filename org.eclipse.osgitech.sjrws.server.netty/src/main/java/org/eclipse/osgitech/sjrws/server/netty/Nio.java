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

import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;

/** Sockets of the JDK. */
final class Nio {

	private Nio() {
	}

	static IoHandlerFactory handlers() {
		return NioIoHandler.newFactory();
	}

	static Class<? extends ServerChannel> channel() {
		return NioServerSocketChannel.class;
	}
}
