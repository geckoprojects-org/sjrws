/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.eclipse.osgitech.sjrws.common.HeaderDelegates;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.sse.InboundSseEvent;
import jakarta.ws.rs.sse.SseEventSource;

/** Receives server-sent events and reconnects when the connection is lost. */
public final class SseSource implements SseEventSource {

	/** A single event cannot fill the memory (CWE-770). */
	private static final int MAX_EVENT_SIZE = 1024 * 1024;

	private record Listener(Consumer<InboundSseEvent> onEvent, Consumer<Throwable> onError, Runnable onComplete) {
	}

	private final TargetImpl target;
	private final List<Listener> listeners = new CopyOnWriteArrayList<>();
	private final CountDownLatch connected = new CountDownLatch(1);
	private volatile long reconnectDelay;
	private volatile Response response;
	private volatile boolean closed;
	private Thread thread;
	private String lastEventId;
	private boolean afterReturn;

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
				Thread.sleep(reconnectDelay);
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
		InvocationBuilder request = (InvocationBuilder) target.request(MediaType.SERVER_SENT_EVENTS_TYPE);
		request.header(HttpHeaders.CACHE_CONTROL, "no-cache");
		if (lastEventId != null) {
			request.header(HttpHeaders.LAST_EVENT_ID_HEADER, lastEventId);
		}
		try (Response current = request.build("GET").invoke(true)) {
			response = current;
			if (closed || current.getStatus() == 204) {
				return false;
			}
			if (current.getStatus() == 503 && current.getHeaderString(HttpHeaders.RETRY_AFTER) != null) {
				reconnectDelay = retryAfter(current.getHeaderString(HttpHeaders.RETRY_AFTER));
				return true;
			}
			if (current.getStatus() != 200) {
				current.bufferEntity();
				error(InvocationImpl.exception(current));
				return false;
			}
			if (!MediaType.SERVER_SENT_EVENTS_TYPE.isCompatible(current.getMediaType())) {
				error(new ProcessingException("The response is not an event stream"));
				return false;
			}
			connected.countDown();
			try (InputStream in = new BufferedInputStream(current.readEntity(InputStream.class))) {
				read(in);
			}
			return true;
		} catch (IOException | RuntimeException e) {
			if (!closed) {
				error(e);
			}
			return !closed;
		} finally {
			connected.countDown();
		}
	}

	private static long retryAfter(String value) {
		try {
			return Math.max(0, Long.parseLong(value.trim())) * 1000;
		} catch (NumberFormatException e) {
			Date date = HeaderDelegates.parseDate(value);
			return Math.max(0, date.getTime() - System.currentTimeMillis());
		}
	}

	private void error(Throwable failure) {
		for (Listener listener : listeners) {
			if (listener.onError() != null) {
				listener.onError().accept(failure);
			}
		}
	}

	/** Parses the stream, see the section on interpreting an event stream in the HTML standard. */
	private void read(InputStream in) throws IOException {
		StringBuilder data = null;
		StringBuilder comment = null;
		String name = null;
		String id = null;
		long delay = -1;
		for (String line = line(in); line != null && !closed; line = line(in)) {
			if (line.isEmpty()) {
				if (data != null || comment != null || name != null || id != null || delay >= 0) {
					InboundEvent event = new InboundEvent(target, id == null ? lastEventId : id, name,
							comment == null ? null : comment.toString(), delay, data == null ? "" : data.toString());
					if (data != null || comment != null) {
						for (Listener listener : listeners) {
							listener.onEvent().accept(event);
						}
					}
				}
				data = null;
				comment = null;
				name = null;
				id = null;
				delay = -1;
				continue;
			}
			int colon = line.indexOf(':');
			String field = colon < 0 ? line : line.substring(0, colon);
			String value = colon < 0 ? "" : line.substring(colon + 1);
			if (value.startsWith(" ")) {
				value = value.substring(1);
			}
			switch (field) {
			case "" -> comment = append(comment, value);
			case "data" -> data = append(data, value);
			case "event" -> name = value;
			case "id" -> {
				if (value.indexOf('\0') < 0) {
					id = value;
					lastEventId = value;
				}
			}
			case "retry" -> {
				if (!value.isEmpty() && value.length() < 10 && value.chars().allMatch(c -> c >= '0' && c <= '9')) {
					delay = Long.parseLong(value);
					reconnectDelay = delay;
				}
			}
			default -> {
				// unknown fields are ignored
			}
			}
		}
	}

	private static StringBuilder append(StringBuilder existing, String value) throws IOException {
		StringBuilder sb = existing == null ? new StringBuilder() : existing.append('\n');
		if (sb.length() + value.length() > MAX_EVENT_SIZE) {
			throw new IOException("The event is too large");
		}
		return sb.append(value);
	}

	/** Lines can end with CR, LF or both. */
	private String line(InputStream in) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(80);
		for (int b = in.read(); b >= 0; b = in.read()) {
			if (b == '\n' && afterReturn && bytes.size() == 0) {
				// second half of a CRLF
				afterReturn = false;
				continue;
			}
			afterReturn = b == '\r';
			if (b == '\n') {
				return bytes.toString(StandardCharsets.UTF_8);
			}
			if (b == '\r') {
				return bytes.toString(StandardCharsets.UTF_8);
			}
			if (bytes.size() >= MAX_EVENT_SIZE) {
				throw new IOException("The event is too large");
			}
			bytes.write(b);
		}
		return null;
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
