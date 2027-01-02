/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.SseBroadcaster;
import jakarta.ws.rs.sse.SseEventSink;

/** Sends events to several clients. */
final class Broadcaster implements SseBroadcaster {

	private final List<SseEventSink> sinks = new CopyOnWriteArrayList<>();
	private final List<BiConsumer<SseEventSink, Throwable>> errorListeners = new CopyOnWriteArrayList<>();
	private final List<Consumer<SseEventSink>> closeListeners = new CopyOnWriteArrayList<>();
	private volatile boolean closed;

	private void open() {
		if (closed) {
			throw new IllegalStateException("The broadcaster is closed");
		}
	}

	@Override
	public void onError(BiConsumer<SseEventSink, Throwable> listener) {
		open();
		errorListeners.add(listener);
	}

	@Override
	public void onClose(Consumer<SseEventSink> listener) {
		open();
		closeListeners.add(listener);
	}

	@Override
	public void register(SseEventSink sink) {
		open();
		sinks.add(sink);
		if (sink instanceof EventSink own) {
			// a broadcaster which rarely sends would otherwise keep every client that has ever been there
			own.whenEnded(this::remove);
		}
	}

	@Override
	public CompletionStage<?> broadcast(OutboundSseEvent event) {
		open();
		if (event == null) {
			throw new IllegalArgumentException("The event is null");
		}
		List<CompletableFuture<?>> results = new ArrayList<>(sinks.size());
		for (SseEventSink sink : sinks) {
			if (sink.isClosed()) {
				remove(sink);
				continue;
			}
			try {
				CompletionStage<?> stage = sink instanceof EventSink own ? own.send(event, true) : sink.send(event);
				results.add(stage.handle((result, failure) -> {
					if (failure != null) {
						failed(sink, failure);
					}
					return null;
				}).toCompletableFuture());
			} catch (IllegalStateException e) {
				remove(sink);
			}
		}
		return CompletableFuture.allOf(results.toArray(CompletableFuture[]::new));
	}

	private void failed(SseEventSink sink, Throwable failure) {
		errorListeners.forEach(l -> l.accept(sink, failure));
		if (sink.isClosed()) {
			remove(sink);
		}
	}

	private void remove(SseEventSink sink) {
		if (sinks.remove(sink)) {
			closeListeners.forEach(l -> l.accept(sink));
		}
	}

	@Override
	public void close() {
		close(true);
	}

	@Override
	public void close(boolean cascading) {
		if (closed) {
			return;
		}
		closed = true;
		for (SseEventSink sink : sinks) {
			if (cascading) {
				try {
					sink.close();
				} catch (Exception e) {
					errorListeners.forEach(l -> l.accept(sink, e));
				}
			}
			remove(sink);
		}
	}
}
