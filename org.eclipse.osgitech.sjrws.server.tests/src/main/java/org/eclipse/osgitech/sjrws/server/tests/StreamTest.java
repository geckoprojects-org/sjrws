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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.Router;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport.Connector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

/**
 * An application which writes its own event stream: it resumes a suspended request from another
 * thread with a {@link StreamingOutput} that never ends by itself, and flushes after each event.
 */
@Timeout(60)
public class StreamTest {

	private static final String HOST = "Host: localhost\r\n";
	private static final String EVENT_STREAM = "text/event-stream";

	/** How long the server has to notice that its client is gone, while it writes every few milliseconds. */
	private static final long NOTICE_SECONDS = 5;

	@Path("/")
	public static class Streams {

		/** What the stream writes next, an empty text ends it. */
		final BlockingQueue<String> pieces = new LinkedBlockingQueue<>();
		final CountDownLatch written = new CountDownLatch(1);
		final CompletableFuture<Throwable> failure = new CompletableFuture<>();

		/** Writes what the test tells it and waits in between. */
		@GET
		@Path("pieces")
		public void pieces(@Suspended AsyncResponse response) {
			resume(response, out -> {
				try {
					for (String piece = pieces.take(); !piece.isEmpty(); piece = pieces.take()) {
						out.write(piece.getBytes(StandardCharsets.UTF_8));
						out.flush();
					}
				} catch (InterruptedException e) {
					throw new IOException(e);
				}
			});
		}

		/** Writes until it fails. */
		@GET
		@Path("ticks")
		public void ticks(@Suspended AsyncResponse response) {
			resume(response, out -> {
				try {
					for (;;) {
						out.write(": tick\n\n".getBytes(StandardCharsets.UTF_8));
						out.flush();
						written.countDown();
						Thread.sleep(10);
					}
				} catch (IOException | RuntimeException e) {
					failure.complete(e);
					throw e;
				} catch (InterruptedException e) {
					failure.complete(e);
				}
			});
		}

		private static void resume(AsyncResponse response, StreamingOutput stream) {
			Thread.startVirtualThread(() -> response.resume(Response.ok(stream, EVENT_STREAM).build()));
		}
	}

	private final Streams streams = new Streams();
	private Connector connector;

	@BeforeEach
	void start() throws IOException {
		ServerTransport transport = ServiceLoader.load(ServerTransport.class).iterator().next();
		Router router = new Router(ServerOptions.of(Map.of(ServerOptions.PORT, 0)));
		router.setApplications(List.of(ApplicationHandler.of(new Application() {

			@Override
			public Set<Object> getSingletons() {
				return Set.of(streams);
			}
		}, "")));
		connector = transport.start(router, router.options());
	}

	@AfterEach
	void stop() {
		// ends the streams which a failed test has left
		streams.pieces.add("");
		if (connector != null) {
			connector.stop(0);
		}
	}

	private Socket request(String path) throws IOException {
		Socket socket = new Socket("localhost", connector.port());
		// a server which keeps something back fails the test
		socket.setSoTimeout(10_000);
		socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\n" + HOST + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
		socket.getOutputStream().flush();
		return socket;
	}

	private static String line(InputStream in) throws IOException {
		ByteArrayOutputStream line = new ByteArrayOutputStream();
		for (int b = in.read(); b != '\n'; b = in.read()) {
			if (b < 0) {
				return line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
			}
			if (b != '\r') {
				line.write(b);
			}
		}
		return line.toString(StandardCharsets.ISO_8859_1);
	}

	/** The status and the headers with their names in lower case. */
	private static Map<String, String> head(InputStream in) throws IOException {
		Map<String, String> headers = new HashMap<>();
		String status = line(in);
		assertNotNull(status, "the connection was closed");
		headers.put("", status);
		for (String line = line(in); line != null && !line.isEmpty(); line = line(in)) {
			int colon = line.indexOf(':');
			headers.put(line.substring(0, colon).toLowerCase(Locale.ROOT), line.substring(colon + 1).strip());
		}
		return headers;
	}

	/** Reads exactly this many bytes of the body, in however many chunks the server has sent them. */
	private static String body(InputStream in, int length, boolean chunked) throws IOException {
		if (!chunked) {
			return new String(in.readNBytes(length), StandardCharsets.UTF_8);
		}
		ByteArrayOutputStream body = new ByteArrayOutputStream();
		try {
			while (body.size() < length) {
				body.write(in.readNBytes(chunkSize(in)));
			}
		} catch (SocketTimeoutException e) {
			throw new AssertionError("Only " + body.size() + " of " + length + " flushed bytes have arrived", e);
		}
		return body.toString(StandardCharsets.UTF_8);
	}

	/** A server may send the line break which ends a chunk together with the next chunk, so it is read here. */
	private static int chunkSize(InputStream in) throws IOException {
		String line = line(in);
		return Integer.parseInt(line.isEmpty() ? line(in) : line, 16);
	}

	/**
	 * The stream waits for the test after each flush. So whatever arrives was sent by the flush, and
	 * not because the response went on or ended.
	 */
	@Test
	void everyFlushReachesTheClientAtOnce() throws Exception {
		try (Socket socket = request("/pieces")) {
			InputStream in = socket.getInputStream();
			String first = "data: one\n\n";
			streams.pieces.add(first);
			Map<String, String> head = head(in);
			assertEquals("HTTP/1.1 200", head.get("").substring(0, 12));
			assertEquals(EVENT_STREAM, head.get("content-type"));
			assertFalse(head.containsKey("content-length"), "a stream has no length");
			boolean chunked = "chunked".equalsIgnoreCase(head.get("transfer-encoding"));
			assertEquals(first, body(in, first.length(), chunked));
			for (String piece : List.of("data: two\n\n", ": comment\n\n", "data: " + "x".repeat(20_000) + "\n\n")) {
				streams.pieces.add(piece);
				assertEquals(piece, body(in, piece.length(), chunked));
			}
			streams.pieces.add("");
			if (chunked) {
				assertEquals(0, chunkSize(in));
			} else {
				assertEquals(-1, in.read());
			}
		}
	}

	/** A server which stops must not leave the application writing, whoever owns the connection. */
	@Test
	void writingFailsWhenTheServerStops() throws Exception {
		try (Socket socket = request("/ticks")) {
			assertEquals("HTTP/1.1 200", head(socket.getInputStream()).get("").substring(0, 12));
			assertTrue(streams.written.await(10, TimeUnit.SECONDS));
			Connector running = connector;
			connector = null;
			running.stop(1);
			assertTrue(streams.failure.get(NOTICE_SECONDS, TimeUnit.SECONDS) instanceof IOException);
		}
	}

	/** The only way for such an application to learn that nobody listens any more. */
	@Test
	void writingFailsWhenTheClientIsGone() throws Exception {
		try (Socket socket = request("/ticks")) {
			assertEquals("HTTP/1.1 200", head(socket.getInputStream()).get("").substring(0, 12));
			assertTrue(streams.written.await(10, TimeUnit.SECONDS));
		}
		// measured on the loopback interface: the second write after the end of the connection, on every transport
		Throwable failure = streams.failure.get(NOTICE_SECONDS, TimeUnit.SECONDS);
		assertTrue(failure instanceof IOException, () -> String.valueOf(failure));
	}
}
