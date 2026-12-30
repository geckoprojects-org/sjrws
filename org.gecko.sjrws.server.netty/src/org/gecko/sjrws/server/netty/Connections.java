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

import java.util.concurrent.Executor;

import javax.net.ssl.SSLEngine;

import org.gecko.sjrws.server.transport.RequestHandler;
import org.gecko.sjrws.server.transport.ServerOptions;

import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.codec.http.HttpDecoderConfig;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpRequestDecoder;
import io.netty.handler.codec.http.HttpResponseEncoder;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.handler.ssl.SslHandler;

/** Sets up new connections and limits their number. */
final class Connections extends ChannelInitializer<Channel> {

	/**
	 * What one read from the network returned is only cut into parts of this size, not copied. The application
	 * has to ask the I/O thread for each part, so everything that has arrived is one, as a read returns at most 64 KB.
	 */
	private static final int CHUNK_SIZE = 64 * 1024;

	private final RequestHandler requests;
	private final ServerOptions options;
	private final Executor executor;
	private final ChannelGroup all;

	Connections(RequestHandler requests, ServerOptions options, Executor executor, ChannelGroup all) {
		this.requests = requests;
		this.options = options;
		this.executor = executor;
		this.all = all;
	}

	/** Leaves ambiguous messages as they are, so that they are rejected (CWE-444). */
	private static final class Decoder extends HttpRequestDecoder {

		Decoder(HttpDecoderConfig config) {
			super(config);
		}

		@Override
		protected void handleTransferEncodingChunkedWithContentLength(HttpMessage message) {
			// the default would remove the length
		}
	}

	@Override
	protected void initChannel(Channel channel) {
		if (all.size() >= options.maxConnections()) {
			channel.close();
			return;
		}
		all.add(channel);
		if (options.tls() != null) {
			SSLEngine engine = options.tls().context().createSSLEngine();
			engine.setUseClientMode(false);
			engine.setSSLParameters(options.tls().serverParameters());
			channel.pipeline().addLast(new SslHandler(engine));
		}
		channel.pipeline().addLast(
				new Decoder(new HttpDecoderConfig().setMaxInitialLineLength(options.maxHeaderSize())
						.setMaxHeaderSize(options.maxHeaderSize()).setMaxChunkSize(CHUNK_SIZE)),
				new HttpResponseEncoder(), new FlowControlHandler(), new Connection(requests, options, executor));
	}
}
