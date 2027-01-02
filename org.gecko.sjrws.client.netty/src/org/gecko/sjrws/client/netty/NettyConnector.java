/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.netty;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;

import org.gecko.sjrws.client.transport.ClientOptions;
import org.gecko.sjrws.client.transport.ClientTransport.Connector;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.client.transport.TransportResponse;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ConnectTimeoutException;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpDecoderConfig;
import io.netty.handler.proxy.HttpProxyHandler;
import io.netty.handler.ssl.SslHandler;
import io.netty.resolver.NoopAddressResolverGroup;
import io.netty.util.concurrent.DefaultThreadFactory;

/** The connections of a client. Those which are not used are kept for the next request. */
final class NettyConnector implements Connector {

	private static final int MAX_HEADER_SIZE = 64 * 1024;
	private static final Set<String> REPEATABLE = Set.of("GET", "HEAD", "OPTIONS", "PUT", "DELETE", "TRACE");

	/** Connections with the same address can be used for the same requests. */
	record Address(boolean secure, String host, int port) {

		static Address of(URI uri) throws IOException {
			boolean secure = "https".equalsIgnoreCase(uri.getScheme());
			if (uri.getHost() == null || !secure && !"http".equalsIgnoreCase(uri.getScheme())) {
				throw new IOException("Not an HTTP address with a host: " + uri.getScheme() + "://" + uri.getAuthority());
			}
			return new Address(secure, uri.getHost(), uri.getPort() < 0 ? secure ? 443 : 80 : uri.getPort());
		}

		String header() {
			return port == (secure ? 443 : 80) ? host : host + ":" + port;
		}
	}

	private final ClientOptions options;
	private final EventLoopGroup loop = new MultiThreadIoEventLoopGroup(1, new DefaultThreadFactory("sjrws-client-netty", true),
			NioIoHandler.newFactory());
	/** By server. An entry goes with the last connection to its server. */
	final Map<Address, ConcurrentLinkedDeque<Connection>> idle = new ConcurrentHashMap<>();
	private final Set<Channel> open = ConcurrentHashMap.newKeySet();
	private volatile boolean closed;

	NettyConnector(ClientOptions options) {
		this.options = options;
	}

	@Override
	public TransportResponse send(TransportRequest request) throws IOException, InterruptedException {
		Deadline deadline = new Deadline(options.readTimeout());
		try (InputStream body = request.body()) {
			Address address = Address.of(request.uri());
			boolean absolute = options.proxy() != null && !address.secure();
			Connection reused = reuse(address);
			if (reused != null) {
				Exchange exchange = new Exchange(reused);
				try {
					return exchange.send(request, address, absolute, deadline);
				} catch (SocketTimeoutException e) {
					throw e;
				} catch (IOException e) {
					// the server may have closed the connection just before the request arrived
					if (body != null || exchange.isAnswered() || !REPEATABLE.contains(request.method())) {
						throw e;
					}
				}
			}
			return new Exchange(connect(address, deadline)).send(request, address, absolute, deadline);
		} catch (InterruptedIOException e) {
			// the caller reads the entity, and an entity which waits reports an interrupt like this
			if (Thread.interrupted()) {
				InterruptedException interrupted = new InterruptedException();
				interrupted.initCause(e);
				throw interrupted;
			}
			throw e;
		}
	}

	private Connection reuse(Address address) {
		ConcurrentLinkedDeque<Connection> connections = idle.get(address);
		if (connections == null) {
			return null;
		}
		for (Connection connection = connections.pollLast(); connection != null; connection = connections.pollLast()) {
			if (connection.take()) {
				return connection;
			}
		}
		return null;
	}

	/** Called when a request is complete. */
	void release(Address address, Connection connection) {
		// inside, so that it cannot be added to a list which remove() drops at the same time
		idle.compute(address, (a, all) -> {
			ConcurrentLinkedDeque<Connection> list = all == null ? new ConcurrentLinkedDeque<>() : all;
			list.addLast(connection);
			return list;
		});
		if (closed) {
			connection.close();
		}
	}

	void remove(Address address, Connection connection) {
		// without the entry of a server which is not used any more, the map would grow with every address
		idle.computeIfPresent(address, (a, all) -> {
			all.remove(connection);
			return all.isEmpty() ? null : all;
		});
	}

	private Connection connect(Address address, Deadline deadline) throws IOException, InterruptedException {
		InetSocketAddress proxy = options.proxy();
		String host = proxy == null ? address.host() : proxy.getHostString();
		int port = proxy == null ? address.port() : proxy.getPort();
		IOException failure = null;
		for (InetAddress candidate : lookup(host, deadline)) {
			try {
				return connect(address, new InetSocketAddress(candidate, port), deadline);
			} catch (SocketTimeoutException e) {
				throw e;
			} catch (IOException e) {
				if (failure == null) {
					failure = e;
				} else {
					failure.addSuppressed(e);
				}
			}
		}
		throw failure;
	}

	/** With a thread of its own, as the lookup cannot be interrupted and has no time limit. Only a new connection needs it. */
	private static InetAddress[] lookup(String host, Deadline deadline) throws IOException, InterruptedException {
		FutureTask<InetAddress[]> result = new FutureTask<>(() -> InetAddress.getAllByName(host));
		Thread.ofVirtual().name("sjrws-client-netty-lookup").start(result);
		try {
			return result.get(deadline.remaining(), TimeUnit.NANOSECONDS);
		} catch (ExecutionException e) {
			if (e.getCause() instanceof UnknownHostException unknown) {
				throw unknown;
			}
			throw new IOException("The address of " + host + " cannot be found", e.getCause());
		} catch (TimeoutException e) {
			throw Deadline.timeout(e);
		}
	}

	private Connection connect(Address address, InetSocketAddress remote, Deadline deadline) throws IOException, InterruptedException {
		Connection connection = new Connection(this, address);
		boolean tunnel = options.proxy() != null && address.secure();
		SocketAddress target = tunnel ? InetSocketAddress.createUnresolved(address.host(), address.port()) : remote;
		Bootstrap bootstrap = new Bootstrap().group(loop).channel(NioSocketChannel.class)
				.resolver(NoopAddressResolverGroup.INSTANCE)
				.option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) Math.min(Integer.MAX_VALUE, options.connectTimeout().toMillis()))
				.option(ChannelOption.AUTO_READ, false)
				.option(ChannelOption.ALLOCATOR, Buffers.ALLOCATOR)
				// a failed write must not close the connection before the response is read, which explains it
				.option(ChannelOption.AUTO_CLOSE, false).option(ChannelOption.TCP_NODELAY, true)
				.handler(new ChannelInitializer<>() {

					@Override
					protected void initChannel(Channel channel) {
						open.add(channel);
						channel.closeFuture().addListener(f -> open.remove(channel));
						if (tunnel) {
							HttpProxyHandler handler = new HttpProxyHandler(remote);
							handler.setConnectTimeoutMillis(options.connectTimeout().toMillis());
							channel.pipeline().addLast(handler);
						}
						if (address.secure()) {
							SslHandler ssl = new SslHandler(engine(address));
							ssl.setHandshakeTimeoutMillis(options.connectTimeout().toMillis());
							channel.pipeline().addLast(ssl);
						}
						channel.pipeline().addLast(new HttpClientCodec(new HttpDecoderConfig().setMaxHeaderSize(MAX_HEADER_SIZE)
								.setMaxInitialLineLength(MAX_HEADER_SIZE), false, false), connection);
					}
				});
		ChannelFuture future;
		try {
			future = bootstrap.connect(target);
		} catch (IllegalStateException e) {
			throw new IOException("The client is closed", e);
		}
		boolean complete = false;
		try {
			complete = future.await(deadline.remaining(), TimeUnit.NANOSECONDS);
		} finally {
			if (!complete) {
				future.cancel(true);
				future.channel().close();
			}
		}
		if (!complete) {
			throw Deadline.timeout(null);
		}
		if (future.cause() instanceof ConnectTimeoutException) {
			throw Deadline.timeout(future.cause());
		} else if (!future.isSuccess()) {
			throw new IOException("Cannot connect to " + address.host() + ":" + address.port(), future.cause());
		}
		if (closed) {
			future.channel().close();
			throw new IOException("The client is closed");
		}
		return connection;
	}

	private SSLEngine engine(Address address) {
		SSLEngine engine = options.tls().context().createSSLEngine(address.host(), address.port());
		engine.setUseClientMode(true);
		SSLParameters parameters = options.tls().clientParameters();
		parameters.setEndpointIdentificationAlgorithm("HTTPS");
		engine.setSSLParameters(parameters);
		return engine;
	}

	@Override
	public void close() {
		closed = true;
		open.forEach(Channel::close);
		loop.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly(2, TimeUnit.SECONDS);
	}

	/** The time until the headers of the response have to arrive. */
	static final class Deadline {

		private final long end;
		private final boolean endless;

		Deadline(Duration timeout) {
			endless = timeout.isZero();
			end = System.nanoTime() + (endless ? 0 : timeout.toNanos());
		}

		/** Nanoseconds. */
		long remaining() throws SocketTimeoutException {
			if (endless) {
				return Long.MAX_VALUE;
			}
			long result = end - System.nanoTime();
			if (result <= 0) {
				throw timeout(null);
			}
			return result;
		}

		static SocketTimeoutException timeout(Throwable cause) {
			SocketTimeoutException result = new SocketTimeoutException("Timeout while waiting for the response");
			result.initCause(cause);
			return result;
		}
	}
}
