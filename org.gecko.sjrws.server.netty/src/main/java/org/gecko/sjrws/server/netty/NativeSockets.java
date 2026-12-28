/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.netty;

import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.epoll.EpollServerSocketChannel;

/** Native sockets for Linux. A separate class, because the library is optional. */
final class NativeSockets {

	private NativeSockets() {
	}

	static boolean isAvailable() {
		return Epoll.isAvailable();
	}

	static IoHandlerFactory handlers() {
		return EpollIoHandler.newFactory();
	}

	static Class<? extends ServerChannel> channel() {
		return EpollServerSocketChannel.class;
	}
}
