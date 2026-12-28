/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.tests;

import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.RESOURCE;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.await;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.tests.Resources.EmptyApplication;
import org.eclipse.osgitech.sjrws.tests.Resources.Hello;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.jakartars.runtime.dto.ApplicationDTO;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

/**
 * The whiteboard changes while clients hold streams which never end by themselves and connect again
 * at once. The streams are written by the application itself: a suspended request is resumed with a
 * {@link StreamingOutput} which writes until it fails.
 */
@Timeout(90)
class ReloadTest {

	/** Seconds which a change of the whiteboard may take, far less than it would wait for a request. */
	private static final int CHANGE_SECONDS = 2;

	/** Milliseconds without a byte after which a connection counts as hanging: the streams write every 20. */
	private static final int SILENCE_MILLIS = 4000;

	/** The last chunk of a response, which is never part of an event. */
	private static final String END = "\r\n0\r\n\r\n";

	/** An endless stream of events. */
	@Path("feed")
	public static class Feed {

		final AtomicInteger open = new AtomicInteger();

		@GET
		public void get(@Suspended AsyncResponse response) {
			StreamingOutput stream = out -> {
				open.incrementAndGet();
				try {
					for (;;) {
						out.write("data: tick\n\n".getBytes(StandardCharsets.UTF_8));
						out.flush();
						Thread.sleep(20);
					}
				} catch (InterruptedException e) {
					throw new IOException(e);
				} finally {
					open.decrementAndGet();
				}
			};
			Thread.startVirtualThread(() -> response.resume(Response.ok(stream, "text/event-stream").build()));
		}
	}

	/** A resource which comes and goes while others of its application stay. */
	@Path("other")
	public static class Other {

		@GET
		public String get() {
			return "other";
		}
	}

	/** An extension which only has to exist. */
	public static class Marker implements ContainerResponseFilter {

		@Override
		public void filter(ContainerRequestContext request, ContainerResponseContext response) {
			response.getHeaders().putSingle("X-Marker", "yes");
		}
	}

	/** Reads a stream and connects again as soon as it ends, like a browser does. */
	private final class Listener implements Runnable {

		private final String path;
		final Map<String, Integer> outcomes = new ConcurrentHashMap<>();
		final AtomicInteger connects = new AtomicInteger();
		volatile boolean reading;
		volatile boolean done;
		private volatile Socket socket;
		private final Thread thread;

		Listener(String path) {
			this.path = path;
			thread = Thread.startVirtualThread(this);
		}

		@Override
		public void run() {
			while (!done) {
				String outcome;
				try {
					outcome = listen();
				} catch (SocketTimeoutException e) {
					outcome = "hanging";
				} catch (IOException e) {
					outcome = "cut";
				} catch (RuntimeException e) {
					outcome = e.toString();
				}
				reading = false;
				if (!done) {
					outcomes.merge(outcome, 1, Integer::sum);
				}
			}
		}

		/** @return the status if it is not 200, otherwise how the stream ended */
		private String listen() throws IOException {
			// the address changes when the server is started again
			String endpoint = whiteboard.reference() == null ? null : whiteboard.endpoint();
			if (endpoint == null) {
				return "503";
			}
			URI address = URI.create(endpoint + path);
			try (Socket connection = new Socket(address.getHost(), address.getPort())) {
				socket = connection;
				if (done) {
					// stop() closed the connection before this one and does not know this one
					return "cut";
				}
				connection.setSoTimeout(SILENCE_MILLIS);
				connects.incrementAndGet();
				connection.getOutputStream().write(("GET " + address.getRawPath() + " HTTP/1.1\r\nHost: " + address.getAuthority()
						+ "\r\nAccept: text/event-stream\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
				InputStream in = connection.getInputStream();
				String head = head(in);
				if (head == null) {
					return "cut";
				}
				if (!head.startsWith("HTTP/1.1 200")) {
					return head.substring(9, 12);
				}
				byte[] buffer = new byte[4096];
				String last = "";
				for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
					reading = true;
					last = last + new String(buffer, 0, n, StandardCharsets.ISO_8859_1);
					last = last.substring(Math.max(0, last.length() - END.length()));
					if (last.equals(END)) {
						// the connection stays open for the next request
						return "ended";
					}
				}
				return "cut";
			}
		}

		private static String head(InputStream in) throws IOException {
			StringBuilder head = new StringBuilder();
			while (!head.toString().endsWith("\r\n\r\n")) {
				int b = in.read();
				if (b < 0) {
					return null;
				}
				head.append((char) b);
			}
			return head.toString();
		}

		void stop() throws Exception {
			done = true;
			Socket current = socket;
			if (current != null) {
				current.close();
			}
			thread.join(TimeUnit.SECONDS.toMillis(10));
		}
	}

	@InjectBundleContext
	BundleContext context;

	@InjectService
	ConfigurationAdmin configurations;

	private WhiteboardFixture whiteboard;
	private final List<Listener> listeners = new ArrayList<>();

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
	}

	@AfterEach
	void close() throws Exception {
		for (Listener listener : listeners) {
			listener.stop();
		}
		whiteboard.close();
	}

	private Listener listen(String path) {
		Listener result = new Listener(path);
		listeners.add(result);
		await(() -> result.reading);
		return result;
	}

	private Feed feed(String application, String base) {
		whiteboard.add(Application.class, new EmptyApplication(),
				with(Map.of(), "osgi.jakartars.application.base", base, "osgi.jakartars.name", application));
		Feed feed = new Feed();
		whiteboard.add(Feed.class, feed, with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=" + application + ")"));
		return feed;
	}

	private static long millisFor(Runnable action) {
		long start = System.nanoTime();
		action.run();
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
	}

	private void assertNotHanging(Listener listener) {
		assertEquals(null, listener.outcomes.get("hanging"), () -> "a connection got no byte for " + SILENCE_MILLIS + " ms: "
				+ listener.outcomes);
		for (String outcome : listener.outcomes.keySet()) {
			assertTrue(List.of("ended", "cut", "404", "503").contains(outcome), () -> "unexpected: " + listener.outcomes);
		}
	}

	/**
	 * Extensions and applications come and go. No change may wait for a stream, no client may be left
	 * with a connection on which nothing happens, and the application which nothing was changed for
	 * keeps its stream.
	 */
	@Test
	void changesWithOpenStreams() throws Exception {
		Feed main = feed("main", "/main");
		Feed stable = feed("stable", "/stable");
		whiteboard.add(Hello.class, new Hello("main"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=main)"));
		List<Listener> clients = Stream.of(1, 2, 3).map(i -> listen("main/feed")).toList();
		Listener bystander = listen("stable/feed");
		String select = "(osgi.jakartars.name=main)";
		List<Long> millis = new ArrayList<>();
		for (int round = 0; round < 5; round++) {
			ServiceRegistration<?>[] extension = new ServiceRegistration<?>[1];
			millis.add(millisFor(() -> extension[0] = whiteboard.add(ContainerResponseFilter.class, new Marker(),
					with(WhiteboardFixture.EXTENSION, "osgi.jakartars.application.select", select, "osgi.jakartars.name", "marker"))));
			assertEquals("yes", whiteboard.get("main/hello").headers().firstValue("X-Marker").orElse(null));
			millis.add(millisFor(extension[0]::unregister));
			assertEquals(null, whiteboard.get("main/hello").headers().firstValue("X-Marker").orElse(null));
			ServiceRegistration<?>[] application = new ServiceRegistration<?>[1];
			millis.add(millisFor(() -> application[0] = whiteboard.add(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/extra", "osgi.jakartars.name", "extra"))));
			ServiceRegistration<Hello> hello = whiteboard.add(Hello.class, new Hello("extra"),
					with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=extra)"));
			assertEquals("extra", whiteboard.get("extra/hello").body());
			millis.add(millisFor(application[0]::unregister));
			millis.add(millisFor(hello::unregister));
			assertEquals(404, whiteboard.status("extra/hello"));
			// every client is back before the next change
			for (Listener client : clients) {
				await(() -> client.reading);
			}
		}
		assertTrue(millis.stream().allMatch(m -> m < TimeUnit.SECONDS.toMillis(CHANGE_SECONDS)), () -> "changes took " + millis);
		for (Listener client : clients) {
			assertNotHanging(client);
		}
		assertEquals(Map.of(), bystander.outcomes, "the stream of the other application was ended");
		assertEquals(1, bystander.connects.get());
		assertTrue(bystander.reading);

		for (Listener listener : listeners) {
			listener.stop();
		}
		// the applications notice that nobody listens any more
		await(() -> main.open.get() == 0 && stable.open.get() == 0);
		RuntimeDTO runtime = whiteboard.runtime().getRuntimeDTO();
		assertEquals(List.of("main", "stable"), Stream.of(runtime.applicationDTOs).map(a -> a.name).sorted().toList());
		for (ApplicationDTO application : runtime.applicationDTOs) {
			assertEquals(application.name.equals("main") ? 2 : 1, application.resourceDTOs.length, application.name);
			assertTrue(Stream.of(application.extensionDTOs).noneMatch(e -> "marker".equals(e.name)), application.name);
		}
		assertEquals(0, runtime.failedApplicationDTOs.length + runtime.failedExtensionDTOs.length + runtime.failedResourceDTOs.length);
		assertEquals("main", whiteboard.get("main/hello").body());
		Listener again = listen("main/feed");
		assertTrue(again.reading);
	}

	/** Registers or unregisters something and waits until the whiteboard has processed exactly that. */
	private long change(List<Long> millis, Runnable action) {
		long before = whiteboard.changeCount();
		long start = System.nanoTime();
		action.run();
		while (whiteboard.changeCount() == before) {
			assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "the whiteboard did not process a change");
			Thread.onSpinWait();
		}
		millis.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
		return whiteboard.changeCount() - before;
	}

	/**
	 * Resources, extensions and applications come and go while callers send requests all the time. A request
	 * sees the old or the new state and nothing in between: none fails, none is refused, a resource which was
	 * not changed always answers, and each change of a service is one change of the whiteboard.
	 */
	@Test
	void noRequestIsLostWhileServicesComeAndGo() throws Exception {
		String select = "(osgi.jakartars.name=main)";
		for (String name : List.of("main", "stable")) {
			whiteboard.add(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/" + name, "osgi.jakartars.name", name));
			whiteboard.add(Hello.class, new Hello(name),
					with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=" + name + ")"));
		}
		Map<String, Integer> outcomes = new ConcurrentHashMap<>();
		Map<String, String> details = new ConcurrentHashMap<>();
		AtomicBoolean done = new AtomicBoolean();
		List<Thread> callers = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			callers.add(Thread.startVirtualThread(() -> {
				while (!done.get()) {
					for (String path : List.of("main/hello", "stable/hello", "main/other", "extra/hello")) {
						String outcome;
						try {
							HttpResponse<String> response = whiteboard.getAsync(path).get(20, TimeUnit.SECONDS);
							outcome = response.statusCode() == 200 ? response.body() : String.valueOf(response.statusCode());
							if (response.statusCode() == 500 && response.headers().firstValue("X-Error-Id").isEmpty()) {
								outcome = "500 of the container";
							}
							if (response.statusCode() != 200 && response.statusCode() != 404) {
								// what the server or its container says about it
								details.putIfAbsent(path + " " + outcome, response.headers().map() + " " + response.body());
							}
						} catch (Exception e) {
							outcome = String.valueOf(e.getCause() == null ? e : e.getCause());
						}
						outcomes.merge(path + " " + outcome, 1, Integer::sum);
					}
				}
			}));
		}
		List<Long> millis = new ArrayList<>();
		List<Long> counts = new ArrayList<>();
		long first = whiteboard.changeCount();
		int rounds = 25;
		for (int round = 0; round < rounds; round++) {
			ServiceRegistration<?>[] registration = new ServiceRegistration<?>[1];
			counts.add(change(millis, () -> registration[0] = whiteboard.register(ContainerResponseFilter.class, new Marker(),
					with(WhiteboardFixture.EXTENSION, "osgi.jakartars.application.select", select, "osgi.jakartars.name", "marker"))));
			counts.add(change(millis, registration[0]::unregister));
			counts.add(change(millis, () -> registration[0] = whiteboard.register(Other.class, new Other(),
					with(RESOURCE, "osgi.jakartars.application.select", select))));
			counts.add(change(millis, registration[0]::unregister));
			counts.add(change(millis, () -> registration[0] = whiteboard.register(Application.class, new EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/extra", "osgi.jakartars.name", "extra"))));
			ServiceRegistration<?>[] hello = new ServiceRegistration<?>[1];
			counts.add(change(millis, () -> hello[0] = whiteboard.register(Hello.class, new Hello("extra"),
					with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=extra)"))));
			counts.add(change(millis, hello[0]::unregister));
			counts.add(change(millis, registration[0]::unregister));
		}
		done.set(true);
		for (Thread caller : callers) {
			caller.join(TimeUnit.SECONDS.toMillis(30));
		}
		String summary = outcomes + ", milliseconds for a change: " + millis.stream().mapToLong(Long::longValue).summaryStatistics()
				+ (details.isEmpty() ? "" : ", " + details);
		Set<String> allowed = Set.of("main/hello main", "stable/hello stable", "main/other other", "main/other 404",
				"extra/hello extra", "extra/hello 404");
		// In a servlet container each application has a servlet of its own. A request which the container has
		// assigned to that servlet while the application is removed gets the status 500 from Apache Felix HTTP
		// ("Servlet has been unregistered") instead of 404. It was sent to an application which is gone either way.
		Set<String> tolerated = Set.of("extra/hello 500 of the container");
		assertEquals(Set.of(), outcomes.keySet().stream().filter(o -> !allowed.contains(o) && !tolerated.contains(o))
				.collect(Collectors.toSet()), summary);
		assertTrue(outcomes.keySet().containsAll(allowed), "every state has to be seen by the callers: " + summary);
		assertTrue(outcomes.getOrDefault("extra/hello 500 of the container", 0) <= rounds, summary);
		assertTrue(millis.stream().allMatch(m -> m < TimeUnit.SECONDS.toMillis(CHANGE_SECONDS)), summary);
		// nothing which is processed later than the change it belongs to
		Thread.sleep(300);
		assertEquals(rounds * 8L, whiteboard.changeCount() - first, () -> "changes of the whiteboard for each change of a service: " + counts);
		RuntimeDTO runtime = whiteboard.runtime().getRuntimeDTO();
		assertEquals(0, runtime.failedApplicationDTOs.length + runtime.failedExtensionDTOs.length + runtime.failedResourceDTOs.length);
		System.out.println("noRequestIsLostWhileServicesComeAndGo: " + summary);
	}

	/**
	 * A service which is unregistered must not stay in use by streams which never end, and the event
	 * must not wait for them as it waits for ordinary requests.
	 */
	@Test
	void unregisteringEndsTheStreamsOfTheService() throws Exception {
		Feed feed = new Feed();
		ServiceRegistration<Feed> registration = whiteboard.add(Feed.class, feed, RESOURCE);
		List<Listener> clients = Stream.of(1, 2, 3).map(i -> listen("feed")).toList();
		long millis = millisFor(registration::unregister);
		assertTrue(millis < TimeUnit.SECONDS.toMillis(CHANGE_SECONDS), () -> "took " + millis);
		await(() -> feed.open.get() == 0);
		for (Listener client : clients) {
			// it connects again and learns that there is nothing any more
			await(() -> client.outcomes.containsKey("404"));
			assertNotHanging(client);
		}
	}

	/** The time for running requests is the only one which stopping may take, whatever the streams do. */
	@Test
	void stoppingWithOpenStreamsIsLimited() throws Exception {
		whiteboard.configure(configurations, Map.of("sjrws.shutdown.timeout", 2));
		Feed feed = feed("main", "/main");
		List<Listener> clients = Stream.of(1, 2, 3).map(i -> listen("main/feed")).toList();
		Bundle bundle = whiteboard.reference().getBundle();
		try {
			long millis = millisFor(() -> {
				try {
					bundle.stop();
				} catch (Exception e) {
					throw new AssertionError(e);
				}
			});
			assertTrue(millis < 3000, () -> "took " + millis);
			// the application is not left writing to nobody
			await(() -> feed.open.get() == 0);
			for (Listener client : clients) {
				await(() -> !client.reading);
				assertNotHanging(client);
			}
		} finally {
			for (Listener listener : listeners) {
				listener.stop();
			}
			bundle.start();
			whiteboard.configure(configurations, Map.of());
		}
	}
}
