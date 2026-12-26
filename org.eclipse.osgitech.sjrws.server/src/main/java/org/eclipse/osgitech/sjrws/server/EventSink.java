/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.MessageBodies;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;

import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Connection to a client which receives server-sent events. Events are written in the order in
 * which they were sent, by the thread which finds the queue empty.
 */
final class EventSink implements SseEventSink {

	/** A client which is this far behind is disconnected instead of filling the memory. */
	private static final int MAX_QUEUE = 1024;

	private record Pending(OutboundSseEvent event, CompletableFuture<Object> done) {
	}

	private final ServerRequest request;
	private final Queue<Pending> queue = new ConcurrentLinkedQueue<>();
	private final AtomicInteger work = new AtomicInteger();
	private final AtomicBoolean closed = new AtomicBoolean();
	private OutputStream out;
	private boolean finished;

	EventSink(ServerRequest request) {
		this.request = request;
	}

	@Override
	public boolean isClosed() {
		return closed.get();
	}

	@Override
	public CompletionStage<?> send(OutboundSseEvent event) {
		return send(event, false);
	}

	/** @param detached whether to use another thread, so that a slow client does not block the caller */
	CompletionStage<?> send(OutboundSseEvent event, boolean detached) {
		if (event == null) {
			throw new IllegalArgumentException("The event is null");
		}
		if (closed.get()) {
			throw new IllegalStateException("The event sink is closed");
		}
		Pending pending = new Pending(event, new CompletableFuture<>());
		if (work.get() >= MAX_QUEUE) {
			fail(pending, new IOException("The client is too slow"));
			closed.set(true);
			request.exchange.abort();
			return pending.done();
		}
		queue.add(pending);
		run(detached);
		return pending.done();
	}

	/** Sends the response headers when the resource method is complete, even without an event. */
	void start() {
		run(false);
	}

	private void run(boolean detached) {
		if (work.getAndIncrement() == 0) {
			if (detached) {
				Thread.startVirtualThread(this::drain);
			} else {
				drain();
			}
		}
	}

	private void drain() {
		int missed = 1;
		while (missed != 0) {
			if (!finished) {
				write();
			}
			missed = work.addAndGet(-missed);
		}
	}

	private void write() {
		Pending pending = null;
		try {
			if (out == null) {
				out = request.application.openEventStream(request);
				out.flush();
			}
			while ((pending = queue.poll()) != null) {
				out.write(format(pending.event()));
				out.flush();
				pending.done().complete(pending.event());
			}
			if (closed.get()) {
				finished = true;
				out.close();
				request.application.release(request, null, false);
			}
		} catch (IOException | RuntimeException e) {
			finished = true;
			closed.set(true);
			if (pending != null) {
				fail(pending, e);
			}
			for (Pending p = queue.poll(); p != null; p = queue.poll()) {
				fail(p, e);
			}
			request.application.release(request, e, true);
		}
	}

	private static void fail(Pending pending, Exception cause) {
		pending.done().completeExceptionally(cause);
	}

	private byte[] format(OutboundSseEvent event) throws IOException {
		ByteArrayOutputStream result = new ByteArrayOutputStream(128);
		if (event.getComment() != null) {
			for (String line : event.getComment().split("\r\n|\r|\n", -1)) {
				field(result, "", line);
			}
		}
		field(result, "event", event.getName());
		if (event.getData() != null) {
			ByteArrayOutputStream data = new ByteArrayOutputStream(128);
			MessageBodies.write(request.application.providers(), List.of(), event.getData(), event.getType(),
					event.getGenericType(), ResponseImpl.NO_ANNOTATIONS, event.getMediaType(), new Headers<>(), data,
					new HashMap<>());
			for (String line : data.toString(StandardCharsets.UTF_8).split("\r\n|\r|\n", -1)) {
				field(result, "data", line);
			}
		}
		field(result, "id", event.getId());
		if (event.isReconnectDelaySet()) {
			field(result, "retry", Long.toString(event.getReconnectDelay()));
		}
		result.write('\n');
		return result.toByteArray();
	}

	private static void field(ByteArrayOutputStream out, String name, String value) {
		if (value != null) {
			out.writeBytes((name + ": " + value + '\n').getBytes(StandardCharsets.UTF_8));
		}
	}

	@Override
	public void close() {
		if (closed.compareAndSet(false, true)) {
			run(false);
		}
	}
}
