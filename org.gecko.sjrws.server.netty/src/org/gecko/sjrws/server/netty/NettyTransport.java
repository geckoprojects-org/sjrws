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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.server.transport.RequestHandler;
import org.gecko.sjrws.server.transport.RequestLimiter;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.gecko.sjrws.spi.Settings;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.ServerChannelRecvByteBufAllocator;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.GlobalEventExecutor;

import org.osgi.service.component.annotations.Component;

/**
 * Uses Netty with two I/O threads and a virtual thread for each request. The epoll transport of Linux
 * is used if it is available.
 */
@Component
public final class NettyTransport implements ServerTransport {

	private static final String PREFIX = "sjrws.netty.";

	/** Number of I/O threads, few are enough as requests are processed by others. */
	public static final String THREADS = "sjrws.netty.threads";

	/** The second one raises the throughput of uploads and event streams by more than half, more add little. */
	private static final int DEFAULT_THREADS = Math.min(2, Runtime.getRuntime().availableProcessors());

	/**
	 * How many waiting connections an I/O thread accepts before it goes on with the others. With the 16 of Netty,
	 * new ones waited for seconds while the thread was busy with many open ones.
	 */
	private static final int MAX_ACCEPTED = 1024;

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
		int threads = (int) new Settings(options.properties(), PREFIX).number("threads", DEFAULT_THREADS, 1, 1024);
		boolean epoll = isEpollAvailable();
		EventLoopGroup loops = new MultiThreadIoEventLoopGroup(threads, new DefaultThreadFactory("sjrws-netty", true),
				epoll ? NativeSockets.handlers() : Nio.handlers());
		ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("sjrws-", 0).factory());
		RequestLimiter limiter = new RequestLimiter(handler, options);
		ChannelGroup connections = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
		ChannelFuture bound = new ServerBootstrap().group(loops).channel(epoll ? NativeSockets.channel() : Nio.channel())
				.option(ChannelOption.RECVBUF_ALLOCATOR, new ServerChannelRecvByteBufAllocator().maxMessagesPerRead(MAX_ACCEPTED))
				.childOption(ChannelOption.ALLOCATOR, Buffers.ALLOCATOR).childOption(ChannelOption.AUTO_READ, false).childOption(ChannelOption.TCP_NODELAY, true)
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
