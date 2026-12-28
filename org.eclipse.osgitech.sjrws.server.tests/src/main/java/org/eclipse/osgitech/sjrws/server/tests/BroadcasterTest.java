/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.Router;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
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
 * One broadcaster for many subscribers: a subscriber which is gone or too slow must not keep the
 * others from their events, and everybody who waits for something has to get an answer.
 */
@Timeout(120)
class BroadcasterTest {

	@Path("/")
	public static class Service {

		final BlockingQueue<SseEventSink> subscribed = new LinkedBlockingQueue<>();
		final List<SseEventSink> closed = new CopyOnWriteArrayList<>();
		final List<Throwable> failures = new CopyOnWriteArrayList<>();
		volatile Sse sse;
		private SseBroadcaster broadcaster;

		@GET
		@Path("subscribe")
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public synchronized void subscribe(@Context SseEventSink sink, @Context Sse sse) {
			if (broadcaster == null) {
				this.sse = sse;
				broadcaster = sse.newBroadcaster();
				broadcaster.onClose(closed::add);
				broadcaster.onError((failed, failure) -> failures.add(failure));
			}
			broadcaster.register(sink);
			subscribed.add(sink);
		}

		synchronized SseBroadcaster broadcaster() {
			return broadcaster;
		}

		CompletionStage<?> broadcast(String data) {
			return broadcaster().broadcast(sse.newEvent(data));
		}
	}

	/** A subscriber which reads its events and counts them. */
	private final class Reader {

		final AtomicInteger events = new AtomicInteger();
		volatile boolean ended;
		volatile Throwable failure;
		private final InputStream body;

		Reader() throws Exception {
			body = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + connector.port() + "/subscribe")).build(),
					BodyHandlers.ofInputStream()).body();
			Thread.startVirtualThread(() -> {
				try (BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
					for (String line = lines.readLine(); line != null; line = lines.readLine()) {
						if (line.startsWith("data:")) {
							events.incrementAndGet();
						}
					}
				} catch (IOException e) {
					failure = e;
				}
				ended = true;
			});
		}
	}

	private final Service service = new Service();
	private final HttpClient client = HttpClient.newHttpClient();
	private final List<Socket> sockets = new ArrayList<>();
	private ServerTransport.Connector connector;

	@BeforeEach
	void start() throws IOException {
		Router router = new Router(ServerOptions.of(Map.of(ServerOptions.PORT, 0)));
		router.setApplications(List.of(ApplicationHandler.of(new Application() {

			@Override
			public Set<Object> getSingletons() {
				return Set.of(service);
			}
		}, "")));
		connector = ServiceLoader.load(ServerTransport.class).iterator().next().start(router, router.options());
	}

	@AfterEach
	void stop() throws IOException {
		for (Socket socket : sockets) {
			socket.close();
		}
		connector.stop(1);
		client.close();
	}

	/** A subscriber which sends the request and then reads nothing. */
	private Socket silentSubscriber() throws Exception {
		Socket socket = new Socket("localhost", connector.port());
		sockets.add(socket);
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

	private static void await(BooleanSupplier condition, String what) throws InterruptedException {
		await(condition, () -> what);
	}

	private static void await(BooleanSupplier condition, Supplier<String> what) throws InterruptedException {
		for (long begin = System.nanoTime(); !condition.getAsBoolean();) {
			assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(30), what);
			Thread.sleep(10);
		}
	}

	private static void assertAllComplete(List<CompletableFuture<?>> stages) throws InterruptedException {
		await(() -> stages.stream().allMatch(CompletableFuture::isDone), "a broadcast was never completed");
	}

	@Test
	void subscriberWhichIsGoneIsRemovedAndTheOthersGoOn() throws Exception {
		Socket gone = silentSubscriber();
		SseEventSink goneSink = subscribed();
		Reader reader = new Reader();
		subscribed();

		gone.close();
		List<CompletableFuture<?>> stages = new ArrayList<>();
		int sent = 0;
		// the server learns that the client is gone at the latest when it writes to it
		for (long begin = System.nanoTime(); service.closed.isEmpty(); sent++) {
			assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(30), "the dead subscriber was never removed");
			stages.add(service.broadcast("event " + sent).toCompletableFuture());
			Thread.sleep(20);
		}
		for (int i = 0; i < 20; i++, sent++) {
			stages.add(service.broadcast("event " + sent).toCompletableFuture());
		}
		int all = sent;
		await(() -> reader.events.get() == all, "the other subscriber missed events: " + reader.events.get() + " of " + all);
		assertAllComplete(stages);
		assertEquals(List.of(goneSink), service.closed, "the close listener is called once for the subscriber which is gone");
		assertTrue(goneSink.isClosed());
		assertFalse(reader.ended, "the other subscriber is still connected");
	}

	@Test
	void slowSubscriberDoesNotHoldBackTheOthers() throws Exception {
		silentSubscriber();
		SseEventSink slowSink = subscribed();
		Reader reader = new Reader();
		SseEventSink fastSink = subscribed();

		String data = "x".repeat(16 * 1024);
		List<CompletableFuture<?>> stages = new ArrayList<>();
		long longest = 0;
		int all = 3000;
		for (int i = 0; i < all; i++) {
			int sent = i;
			// only as fast as a client which reads can follow, or it would count as slow itself
			await(() -> reader.events.get() > sent - 200, () -> "the subscriber which reads got no more events after "
					+ reader.events.get() + " of " + sent + ": its sink is " + (fastSink.isClosed() ? "closed" : "open") + ", its stream "
					+ (reader.ended ? "ended" : "is open") + " " + reader.failure + ", closed sinks " + service.closed.size()
					+ ", failures " + service.failures.stream().map(Throwable::toString).distinct().toList());
			long begin = System.nanoTime();
			stages.add(service.broadcast(data).toCompletableFuture());
			longest = Math.max(longest, System.nanoTime() - begin);
		}
		await(() -> reader.events.get() == all, "the subscriber which reads missed events: " + reader.events.get() + " of " + all);
		assertTrue(longest < TimeUnit.SECONDS.toNanos(2), "a broadcast waited for the slow subscriber: "
				+ TimeUnit.NANOSECONDS.toMillis(longest) + " ms");
		assertAllComplete(stages);
		assertTrue(slowSink.isClosed(), "a subscriber which does not read for " + all + " events is disconnected");
		assertEquals(List.of(slowSink), service.closed, "the close listener is called once, and only for the slow subscriber");
		assertFalse(service.failures.isEmpty(), "the error listener learns about the events which were not delivered");
		assertFalse(fastSink.isClosed());
		assertFalse(reader.ended);
	}

	@Test
	void closingSendsWhatIsQueuedAndEndsTheStreams() throws Exception {
		Reader first = new Reader();
		SseEventSink firstSink = subscribed();
		Reader second = new Reader();
		SseEventSink secondSink = subscribed();

		List<CompletableFuture<?>> stages = new ArrayList<>();
		int all = 200;
		for (int i = 0; i < all; i++) {
			stages.add(service.broadcast("event " + i).toCompletableFuture());
		}
		service.broadcaster().close();

		await(() -> first.ended && second.ended, "the stream of a subscriber did not end");
		assertEquals(all, first.events.get(), "events which were accepted before the close are delivered");
		assertEquals(all, second.events.get());
		assertEquals(null, first.failure);
		assertEquals(null, second.failure);
		assertAllComplete(stages);
		assertTrue(stages.stream().noneMatch(CompletableFuture::isCompletedExceptionally), "no broadcast failed");
		assertEquals(Set.of(firstSink, secondSink), Set.copyOf(service.closed));
		assertEquals(2, service.closed.size(), "the close listener is called once for each subscriber");
		assertEquals(List.of(), service.failures);
		assertThrows(IllegalStateException.class, () -> service.broadcast("late"));
		// closing again changes nothing
		service.broadcaster().close();
		assertEquals(2, service.closed.size());
	}
}
