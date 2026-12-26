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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.spi.Settings;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.GlobalEventExecutor;

import org.osgi.service.component.annotations.Component;

/**
 * Uses Netty with one I/O thread and a virtual thread for each request. The epoll transport of Linux
 * is used if it is available.
 */
@Component
public final class NettyTransport implements ServerTransport {

	private static final String PREFIX = "sjrws.netty.";

	/** Number of I/O threads, one is enough as requests are processed by others. */
	public static final String THREADS = "sjrws.netty.threads";

	private record NettyConnector(Channel server, ChannelGroup connections, EventLoopGroup loops, ExecutorService executor,
			RequestLimiter limiter) implements Connector {

		@Override
		public int port() {
			return ((InetSocketAddress) server.localAddress()).getPort();
		}

		@Override
		public void stop(int graceSeconds) {
			server.close().awaitUninterruptibly();
			limiter.awaitIdle(graceSeconds);
			connections.close().awaitUninterruptibly();
			executor.shutdownNow();
			loops.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly();
		}
	}

	@Override
	public Connector start(RequestHandler handler, ServerOptions options) throws IOException {
		int threads = (int) new Settings(options.properties(), PREFIX).number("threads", 1, 1, 1024);
		boolean epoll = isEpollAvailable();
		EventLoopGroup loops = new MultiThreadIoEventLoopGroup(threads, new DefaultThreadFactory("sjrws-netty", true),
				epoll ? NativeSockets.handlers() : Nio.handlers());
		ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("sjrws-", 0).factory());
		RequestLimiter limiter = new RequestLimiter(handler, options);
		ChannelGroup connections = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
		ChannelFuture bound = new ServerBootstrap().group(loops).channel(epoll ? NativeSockets.channel() : Nio.channel())
				.childOption(ChannelOption.AUTO_READ, false).childOption(ChannelOption.TCP_NODELAY, true)
				.childHandler(new Connections(limiter, options, executor, connections))
				.bind(new InetSocketAddress(options.host(), options.port())).awaitUninterruptibly();
		if (!bound.isSuccess()) {
			executor.shutdownNow();
			loops.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly();
			throw new IOException("Cannot listen at " + options, bound.cause());
		}
		return new NettyConnector(bound.channel(), connections, loops, executor, limiter);
	}

	/** The classes and the native library are optional. */
	private static boolean isEpollAvailable() {
		try {
			return NativeSockets.isAvailable();
		} catch (LinkageError e) {
			return false;
		}
	}
}
