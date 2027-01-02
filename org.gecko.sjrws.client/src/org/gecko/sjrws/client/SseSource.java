/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.gecko.sjrws.client.transport.ClientTransport.Connector;
import org.gecko.sjrws.common.HeaderDelegates;
import org.gecko.sjrws.common.ResponseImpl;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.sse.InboundSseEvent;
import jakarta.ws.rs.sse.SseEventSource;

/** Receives server-sent events and reconnects when the connection is lost. */
public final class SseSource implements SseEventSource {

	private static final Logger LOG = System.getLogger(SseSource.class.getName());

	/** A single event cannot fill the memory (CWE-770). */
	private static final int MAX_EVENT_SIZE = 1024 * 1024;
	/** Milliseconds. A server can ask for patience, but not silence the source for ever. */
	private static final long MAX_DELAY = 60 * 60 * 1000;
	/** Milliseconds. A server cannot make the source connect again and again without a pause. */
	private static final long MIN_DELAY = 100;

	private record Listener(Consumer<InboundSseEvent> onEvent, Consumer<Throwable> onError, Runnable onComplete) {
	}

	private final TargetImpl target;
	private final List<Listener> listeners = new CopyOnWriteArrayList<>();
	private final CountDownLatch connected = new CountDownLatch(1);
	private volatile long reconnectDelay;
	/** Milliseconds the server asked for with its last response, only for the next attempt. Negative if it did not. */
	private long retryAfter = -1;
	private volatile Response response;
	private volatile boolean closed;
	private Thread thread;
	private String lastEventId;
	/** The last id which is in the log because it cannot be sent. */
	private String reportedId;

	private SseSource(TargetImpl target, long reconnectDelay) {
		this.target = target;
		this.reconnectDelay = reconnectDelay;
	}

	/** Found by {@link SseEventSource#target(WebTarget)}. */
	public static final class SourceBuilder extends SseEventSource.Builder {

		private TargetImpl target;
		private long reconnectDelay = 500;

		@Override
		public SseEventSource.Builder target(WebTarget endpoint) {
			if (endpoint == null) {
				throw new NullPointerException("The target is null");
			}
			if (!(endpoint instanceof TargetImpl impl)) {
				throw new IllegalArgumentException("The target belongs to another implementation");
			}
			target = impl;
			return this;
		}

		@Override
		public SseEventSource.Builder reconnectingEvery(long delay, TimeUnit unit) {
			if (delay <= 0) {
				throw new IllegalArgumentException("The delay must be positive");
			}
			reconnectDelay = unit.toMillis(delay);
			return this;
		}

		@Override
		public SseEventSource build() {
			return new SseSource(target, reconnectDelay);
		}
	}

	@Override
	public void register(Consumer<InboundSseEvent> onEvent) {
		register(onEvent, null, null);
	}

	@Override
	public void register(Consumer<InboundSseEvent> onEvent, Consumer<Throwable> onError) {
		register(onEvent, onError, null);
	}

	@Override
	public void register(Consumer<InboundSseEvent> onEvent, Consumer<Throwable> onError, Runnable onComplete) {
		if (onEvent == null) {
			throw new IllegalArgumentException("The consumer is null");
		}
		listeners.add(new Listener(onEvent, onError, onComplete));
	}

	/** Returns when the first connection is established or has failed. */
	@Override
	public void open() {
		synchronized (this) {
			if (thread != null) {
				throw new IllegalStateException("The event source was already opened");
			}
			thread = Thread.ofVirtual().name("sjrws-sse").start(this::run);
		}
		try {
			connected.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	@Override
	public synchronized boolean isOpen() {
		return thread != null && !closed;
	}

	private void run() {
		try {
			while (!closed && connect()) {
				long delay = retryAfter < 0 ? reconnectDelay : retryAfter;
				retryAfter = -1;
				// also ends when the client is closed, the next attempt reports that
				target.client().connections().pause(delay);
			}
		} catch (InterruptedException e) {
			// closed while waiting
		} finally {
			closed = true;
			connected.countDown();
			for (Listener listener : listeners) {
				if (listener.onComplete() != null) {
					listener.onComplete().run();
				}
			}
		}
	}

	/** @return whether to connect again */
	private boolean connect() {
		try {
			InvocationBuilder request = (InvocationBuilder) target.request(MediaType.SERVER_SENT_EVENTS_TYPE);
			request.header(HttpHeaders.CACHE_CONTROL, "no-cache");
			String id = lastEventId == null ? null : header(lastEventId);
			if (id != null) {
				request.header(HttpHeaders.LAST_EVENT_ID_HEADER, id);
			}
			try (ResponseImpl current = request.build("GET").invoke(true)) {
				response = current;
				return !closed && receive(current);
			}
		} catch (IllegalStateException e) {
			// the client is closed or was replaced, and that does not change
			return failed(e, false);
		} catch (IOException | RuntimeException e) {
			return failed(e, !(e.getCause() instanceof IllegalStateException));
		} finally {
			connected.countDown();
		}
	}

	/**
	 * The id as the value of a header, in UTF-8 as the HTML standard says. Every server can choose any id, and one that
	 * cannot be sent must not keep the source from connecting again.
	 *
	 * @return {@code null} if the id is empty or cannot be sent
	 */
	private String header(String id) {
		String value = new String(id.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
		Connector connector = target.client().connector();
		boolean sendable = true;
		boolean control = false;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			sendable &= connector.sendsInHeader(c);
			control |= c < ' ' && c != '\t' || c == 0x7f;
		}
		if (control || !sendable) {
			if (!id.equals(reportedId)) {
				reportedId = id;
				LOG.log(Level.WARNING, "An event source connects again without the id of its last event, so events which were sent "
						+ "in the meantime can be missing: the id has {0}", control ? "a control character, which no header can "
								+ "carry. Correct the server" : "a character which is not ASCII, and this client transport cannot "
								+ "send it. Use jetty or netty, or other ids in the server");
			}
			return null;
		}
		return id.isEmpty() ? null : value;
	}

	private boolean failed(Exception failure, boolean again) {
		if (!closed) {
			error(failure);
		}
		return again && !closed;
	}

	/** @return whether to connect again */
	private boolean receive(ResponseImpl current) throws IOException {
		if (current.getStatus() == 204) {
			return false;
		}
		if (current.getStatus() == 503 && current.getHeaderString(HttpHeaders.RETRY_AFTER) != null) {
			retryAfter = retryAfter(current.getHeaderString(HttpHeaders.RETRY_AFTER));
			return true;
		}
		if (current.getStatus() != 200) {
			// only its beginning: the server can send an error without an end
			error(InvocationImpl.exception(InvocationImpl.buffered(target.client(), current)));
			return false;
		}
		if (!MediaType.SERVER_SENT_EVENTS_TYPE.isCompatible(current.getMediaType())) {
			error(new ProcessingException("The response is not an event stream, so the event source ends. Check the address: "
					+ "the resource has to produce " + MediaType.SERVER_SENT_EVENTS));
			return false;
		}
		connected.countDown();
		try (InputStream in = current.readEntity(InputStream.class)) {
			read(new Lines(in));
		}
		return true;
	}

	/** @return milliseconds, from {@link #MIN_DELAY} to {@link #MAX_DELAY} */
	private static long retryAfter(String value) {
		long seconds;
		try {
			seconds = Long.parseLong(value.trim());
		} catch (NumberFormatException e) {
			Date date = HeaderDelegates.parseDate(value);
			return Math.clamp(date.getTime() - System.currentTimeMillis(), MIN_DELAY, MAX_DELAY);
		}
		return Math.max(Math.clamp(seconds, 0, MAX_DELAY / 1000) * 1000, MIN_DELAY);
	}

	private void error(Throwable failure) {
		for (Listener listener : listeners) {
			if (listener.onError() != null) {
				listener.onError().accept(failure);
			}
		}
	}

	/** Parses the stream, see the section on interpreting an event stream in the HTML standard. */
	private void read(Lines in) throws IOException {
		// most events have one line of data, which needs no copy
		String data = null;
		StringBuilder lines = null;
		StringBuilder comment = null;
		String name = null;
		String id = null;
		long delay = -1;
		for (String line = in.next(); line != null && !closed; line = in.next()) {
			if (line.isEmpty()) {
				if (id != null) {
					// only now: an event which is cut off is not delivered, and the server has to send it again
					lastEventId = id;
				}
				if (data != null || comment != null || name != null || id != null || delay >= 0) {
					InboundEvent event = new InboundEvent(target, id == null ? lastEventId : id, name,
							comment == null ? null : comment.toString(), delay,
							lines != null ? lines.toString() : data == null ? "" : data);
					if (data != null || comment != null) {
						for (Listener listener : listeners) {
							listener.onEvent().accept(event);
						}
					}
				}
				data = null;
				lines = null;
				comment = null;
				name = null;
				id = null;
				delay = -1;
				continue;
			}
			int colon = line.indexOf(':');
			int length = colon < 0 ? line.length() : colon;
			int start = colon < 0 ? line.length() : colon + 1;
			if (start < line.length() && line.charAt(start) == ' ') {
				start++;
			}
			String value = line.substring(start);
			if (length == 0) {
				comment = append(comment, value);
			} else if (named(line, length, "data")) {
				if (data == null) {
					if (value.length() > MAX_EVENT_SIZE) {
						throw new IOException("The event is too large");
					}
					data = value;
				} else {
					if (lines == null) {
						lines = new StringBuilder(data.length() + value.length() + 1).append(data);
					}
					append(lines, value);
				}
			} else if (named(line, length, "event")) {
				name = value;
			} else if (named(line, length, "id")) {
				if (value.indexOf('\0') < 0) {
					id = value;
				}
			} else if (named(line, length, "retry")) {
				if (!value.isEmpty() && value.length() < 10 && value.chars().allMatch(c -> c >= '0' && c <= '9')) {
					delay = Long.parseLong(value);
					reconnectDelay = Math.clamp(delay, MIN_DELAY, MAX_DELAY);
				}
			}
			// unknown fields are ignored
		}
	}

	/** Whether the name of the field of the line, which has the given length, is this one. */
	private static boolean named(String line, int length, String field) {
		return length == field.length() && line.startsWith(field);
	}

	private static StringBuilder append(StringBuilder existing, String value) throws IOException {
		StringBuilder sb = existing == null ? new StringBuilder() : existing.append('\n');
		if (sb.length() + value.length() > MAX_EVENT_SIZE) {
			throw new IOException("The event is too large");
		}
		return sb.append(value);
	}

	/**
	 * The lines of a stream. Reads what has arrived in one piece and searches the ends in it: asking the
	 * stream for every byte costs several times the work for the usual small events.
	 */
	private static final class Lines {

		private final InputStream in;
		private final byte[] block = new byte[8 * 1024];
		private int position;
		private int limit;
		private boolean afterReturn;
		private boolean started;

		Lines(InputStream in) {
			this.in = in;
		}

		/**
		 * Lines can end with CR, LF or both.
		 *
		 * @return {@code null} at the end of the stream, a line without its end is dropped then
		 */
		String next() throws IOException {
			// only for a line that does not end in the block where it began
			ByteArrayOutputStream begun = null;
			for (;;) {
				if (position == limit) {
					// returns as soon as something is there, so an event is not kept back until the block is full
					int n = in.read(block, 0, block.length);
					if (n < 0) {
						return null;
					}
					position = 0;
					limit = n;
					continue;
				}
				if (afterReturn) {
					afterReturn = false;
					if (block[position] == '\n') {
						// second half of a CRLF
						position++;
						continue;
					}
				}
				int end = position;
				while (end < limit && block[end] != '\n' && block[end] != '\r') {
					end++;
				}
				int length = end - position;
				if ((begun == null ? 0 : begun.size()) + length > MAX_EVENT_SIZE) {
					throw new IOException("The event is too large");
				}
				if (end == limit) {
					if (begun == null) {
						begun = new ByteArrayOutputStream(Math.max(2 * length, 80));
					}
					begun.write(block, position, length);
					position = limit;
					continue;
				}
				String line;
				if (begun == null) {
					line = new String(block, position, length, StandardCharsets.UTF_8);
				} else {
					begun.write(block, position, length);
					line = begun.toString(StandardCharsets.UTF_8);
				}
				afterReturn = block[end] == '\r';
				position = end + 1;
				if (!started) {
					started = true;
					// a byte order mark
					return line.startsWith("\ufeff") ? line.substring(1) : line;
				}
				return line;
			}
		}
	}

	@Override
	public boolean close(long timeout, TimeUnit unit) {
		Thread current;
		synchronized (this) {
			closed = true;
			current = thread;
		}
		if (current == null) {
			return true;
		}
		Response open = response;
		if (open != null) {
			open.close();
		}
		if (current == Thread.currentThread()) {
			return true;
		}
		current.interrupt();
		try {
			return current.join(unit.toChronoUnit().getDuration().multipliedBy(timeout));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}
}
