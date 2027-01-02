/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.server.ApplicationHandler;
import org.gecko.sjrws.server.Router;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseBroadcaster;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * A broadcaster which rarely sends, for example only alarms: subscribers which come and go must not
 * stay with it until its next event, or it grows with every connection.
 */
@Timeout(60)
class BroadcasterSubscriberTest {

	private static final int SUBSCRIBERS = 50;

	@Path("/")
	public static class Service {

		final BlockingQueue<SseEventSink> subscribed = new LinkedBlockingQueue<>();
		final List<SseEventSink> closed = new CopyOnWriteArrayList<>();
		private SseBroadcaster broadcaster;

		@GET
		@Path("subscribe")
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public synchronized void subscribe(@Context SseEventSink sink, @Context Sse sse) {
			if (broadcaster == null) {
				broadcaster = sse.newBroadcaster();
				broadcaster.onClose(closed::add);
			}
			broadcaster.register(sink);
			subscribed.add(sink);
		}

		synchronized SseBroadcaster broadcaster() {
			return broadcaster;
		}
	}

	private final Service service = new Service();
	private ServerTransport.Connector connector;

	@BeforeEach
	void start() throws IOException {
		// a transport which cannot tell that a client is gone looks at a silent stream after this time
		Router router = new Router(ServerOptions.of(Map.of(ServerOptions.PORT, 0, ServerOptions.IDLE_TIMEOUT, 1)));
		router.setApplications(List.of(ApplicationHandler.of(new Application() {

			@Override
			public Set<Object> getSingletons() {
				return Set.of(service);
			}
		}, "")));
		connector = ServiceLoader.load(ServerTransport.class).iterator().next().start(router, router.options());
	}

	@AfterEach
	void stop() {
		connector.stop(1);
	}

	private Socket subscribe() throws IOException {
		Socket socket = new Socket("localhost", connector.port());
		socket.getOutputStream().write(("GET /subscribe HTTP/1.1\r\nHost: localhost:" + connector.port() + "\r\n\r\n")
				.getBytes(StandardCharsets.US_ASCII));
		socket.getOutputStream().flush();
		return socket;
	}

	private SseEventSink subscribed() throws InterruptedException {
		SseEventSink sink = service.subscribed.poll(10, TimeUnit.SECONDS);
		assertNotNull(sink, "not subscribed");
		return sink;
	}

	/** @return whether the response ended, with its last chunk or with the connection */
	private static boolean streamEnded(InputStream in) throws IOException {
		StringBuilder response = new StringBuilder();
		for (int b = in.read(); b >= 0; b = in.read()) {
			response.append((char) b);
			if (response.length() >= 7 && response.substring(response.length() - 7).equals("\r\n0\r\n\r\n")) {
				return true;
			}
		}
		return true;
	}

	/** The sinks which the broadcaster still refers to, and with them their requests. */
	private int registered() throws ReflectiveOperationException {
		SseBroadcaster broadcaster = service.broadcaster();
		Field sinks = broadcaster.getClass().getDeclaredField("sinks");
		sinks.setAccessible(true);
		return ((Collection<?>) sinks.get(broadcaster)).size();
	}

	/** Waits for what happens in other threads, so a broadcaster which forgets a little later also passes. */
	private void assertForgotten() throws Exception {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while ((registered() != 0 || service.closed.size() != SUBSCRIBERS) && System.nanoTime() < end) {
			Thread.sleep(50);
		}
		assertEquals(0, registered(), "sinks which are closed are still registered with a broadcaster which sent nothing");
		assertEquals(SUBSCRIBERS, service.closed.size(), "the close listener was told about every subscriber");
	}

	@Test
	void sinksWhichTheApplicationClosedAreForgottenWithoutABroadcast() throws Exception {
		for (int i = 0; i < SUBSCRIBERS; i++) {
			try (Socket socket = subscribe()) {
				SseEventSink sink = subscribed();
				sink.close();
				socket.setSoTimeout(10_000);
				assertTrue(sink.isClosed());
				assertTrue(streamEnded(socket.getInputStream()), "the stream of a closed sink did not end");
			}
		}
		assertForgotten();
	}

	@Test
	void subscribersWhichAreGoneAreForgottenWithoutABroadcast() throws Exception {
		SseEventSink[] sinks = new SseEventSink[SUBSCRIBERS];
		for (int i = 0; i < SUBSCRIBERS; i++) {
			try (Socket socket = subscribe()) {
				sinks[i] = subscribed();
			}
		}
		// the server has noticed that they are gone, so nothing is left to wait for
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
		for (SseEventSink sink : sinks) {
			while (!sink.isClosed()) {
				assertTrue(System.nanoTime() < end, "the server did not notice that a subscriber is gone");
				Thread.sleep(50);
			}
		}
		assertForgotten();
	}
}
