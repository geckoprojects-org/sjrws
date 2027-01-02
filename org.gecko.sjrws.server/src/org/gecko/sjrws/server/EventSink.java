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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.gecko.sjrws.common.ContextLookup;
import org.gecko.sjrws.common.Headers;
import org.gecko.sjrws.common.MessageBodies;
import org.gecko.sjrws.common.ResponseImpl;

import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Connection to a client which receives server-sent events. Events are written in the order in
 * which they were sent, by the thread which finds the queue empty.
 */
final class EventSink implements SseEventSink {

	private static final Logger LOG = System.getLogger(EventSink.class.getName());

	/** A client which is this far behind is disconnected instead of filling the memory. */
	private static final int MAX_QUEUE = 1024;

	/**
	 * Bytes. Events which are already waiting are sent with one flush up to this, which costs the first of
	 * them only the time to format the others.
	 */
	private static final int MAX_BATCH = 8 * 1024;

	private static final Pattern LINE_END = Pattern.compile("\r\n|\r|\n");
	private static final byte[] DATA = "data: ".getBytes(StandardCharsets.UTF_8);

	/** A comment, which clients ignore. */
	private static final OutboundSseEvent PROBE = new OutboundEvent.Builder().comment("").build();

	private record Pending(OutboundSseEvent event, CompletableFuture<Object> done) {
	}

	private final ServerRequest request;
	private final Queue<Pending> queue = new ConcurrentLinkedQueue<>();
	/** Tells whether somebody drains the queue. It is not the length of the queue: it only falls when the queue was found empty. */
	private final AtomicInteger work = new AtomicInteger();
	/** The events in the queue. */
	private final AtomicInteger waiting = new AtomicInteger();
	private final AtomicBoolean closed = new AtomicBoolean();
	/** Written, but not flushed. Only used by the thread which writes. */
	private final List<Pending> unflushed = new ArrayList<>(1);
	private final Frame frame = new Frame();
	private OutputStream out;
	private boolean finished;
	private volatile boolean gone;
	/** Called once when the stream is over, {@code null} afterwards. Guarded by this. */
	private List<Consumer<SseEventSink>> endListeners = List.of();
	/** The next look at a silent stream, if there is one. */
	private volatile Future<?> nextProbe;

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
			throw new IllegalStateException(whyClosed());
		}
		Pending pending = new Pending(event, new CompletableFuture<>());
		if (waiting.get() >= MAX_QUEUE) {
			fail(pending, new IOException("The client is too slow"));
			closed.set(true);
			request.exchange.abort();
			return pending.done();
		}
		waiting.incrementAndGet();
		queue.add(pending);
		run(detached);
		return pending.done();
	}

	/** Applications which do not look at {@link #isClosed()} get this, so it names the cause. */
	private String whyClosed() {
		if (request.ended) {
			return "The event sink is closed, because its application, its resource or an extension which was there when the stream "
					+ "began was removed, or because the server stops. The client can connect again. Check SseEventSink.isClosed() "
					+ "before each event";
		}
		return gone ? "The event sink is closed, because the client closed the connection" : "The event sink is closed";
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
		// filters and writers use what was injected with @Context, also when the application sends in its own thread
		ScopedValue.where(ContextLookup.CURRENT, request).run(() -> {
			int missed = 1;
			while (missed != 0) {
				if (finished) {
					// queued while the stream ended, nobody else would ever complete these
					failQueued(new IOException(whyClosed()));
				} else {
					write();
					if (finished) {
						tellEndListeners();
					}
				}
				missed = work.addAndGet(-missed);
			}
		});
	}

	/** The client closed the connection. The stream ends without anything being sent. Called by any thread. */
	void disconnected() {
		gone = true;
		closed.set(true);
		run(false);
	}

	/**
	 * Writes a comment to a silent stream now and then. A transport which cannot tell that the client
	 * is gone notices it this way, otherwise a stream without events would stay for ever.
	 */
	void probe(int seconds) {
		// the scheduler of the common pool only starts the thread, so it is never blocked
		Future<?> next = ForkJoinPool.commonPool().schedule(() -> Thread.startVirtualThread(() -> {
			if (closed.get()) {
				return;
			}
			if (work.get() == 0) {
				try {
					send(PROBE, false);
				} catch (IllegalStateException e) {
					// closed just now
					return;
				}
			}
			probe(seconds);
		}), seconds, TimeUnit.SECONDS);
		nextProbe = next;
		if (closed.get()) {
			// ended just now, so end() may not have seen this one
			next.cancel(false);
		}
	}

	/** Calls the listener when the stream is over, at once if it is already. The broadcasters forget the sink this way. */
	void whenEnded(Consumer<SseEventSink> listener) {
		synchronized (this) {
			if (endListeners != null) {
				List<Consumer<SseEventSink>> more = new ArrayList<>(endListeners.size() + 1);
				more.addAll(endListeners);
				more.add(listener);
				endListeners = more;
				return;
			}
		}
		listener.accept(this);
	}

	/** Without a lock, as the listeners call the application. */
	private void tellEndListeners() {
		List<Consumer<SseEventSink>> listeners;
		synchronized (this) {
			listeners = endListeners;
			endListeners = null;
		}
		if (listeners == null) {
			return;
		}
		for (Consumer<SseEventSink> listener : listeners) {
			try {
				listener.accept(this);
			} catch (RuntimeException | Error e) {
				LOG.log(Level.WARNING, "A close listener of an SseBroadcaster failed. The event stream has ended nevertheless. "
						+ "Correct the listener", e);
			}
		}
	}

	/** The stream is over. Without cancelling the probe it would keep the request until its time has come. */
	private void end() {
		finished = true;
		Future<?> next = nextProbe;
		if (next != null) {
			next.cancel(false);
		}
	}

	private void write() {
		Pending pending = null;
		// only failures of the connection are normal, everything else is a defect which somebody has to see
		boolean socket = false;
		try {
			if (gone) {
				// no other response can be sent either
				request.responded.set(true);
				socket = true;
				throw new IOException("The client closed the connection");
			}
			if (out == null) {
				out = request.application.openEventStream(request);
				socket = true;
				if (out == null) {
					// for example because the resource method failed
					throw new IOException("Another response was already sent");
				}
				out.flush();
				socket = false;
			}
			int batch = 0;
			while ((pending = queue.poll()) != null) {
				waiting.decrementAndGet();
				try {
					format(pending.event());
				} catch (IOException | RuntimeException | Error e) {
					// the events before it are not lost with it
					socket = true;
					flushWritten();
					socket = false;
					throw e;
				}
				socket = true;
				frame.writeTo(out);
				batch += frame.size();
				unflushed.add(pending);
				// nothing is held back for an event which is not there yet
				if (queue.isEmpty() || batch >= MAX_BATCH) {
					flushWritten();
					batch = 0;
				}
				socket = false;
			}
			if (closed.get()) {
				end();
				socket = true;
				out.close();
				request.application.release(request, null, false);
			}
		} catch (IOException | RuntimeException | Error e) {
			// also an Error, for example because the bundle of a writer was stopped: the request would never be released
			closed.set(true);
			end();
			if (socket && e instanceof IOException) {
				LOG.log(Level.DEBUG, "An event stream ended", e);
			} else {
				LOG.log(Level.WARNING, "The event stream of " + request.resourceMethod.method() + " was aborted because an "
						+ "event or the response headers could not be written. The client gets no more events. "
						+ "Correct the cause which is named below", e);
			}
			for (Pending written : unflushed) {
				fail(written, e);
			}
			unflushed.clear();
			if (pending != null) {
				fail(pending, e);
			}
			failQueued(e);
			request.application.release(request, e, true);
		}
	}

	/** Sends what was written, and tells those who wait for it. */
	private void flushWritten() throws IOException {
		if (unflushed.isEmpty()) {
			return;
		}
		out.flush();
		for (Pending flushed : unflushed) {
			flushed.done().complete(flushed.event());
		}
		unflushed.clear();
	}

	private void failQueued(Throwable cause) {
		for (Pending p = queue.poll(); p != null; p = queue.poll()) {
			waiting.decrementAndGet();
			fail(p, cause);
		}
	}

	private static void fail(Pending pending, Throwable cause) {
		pending.done().completeExceptionally(cause);
	}

	/** The bytes of one event, in a buffer which is used again for the next one. */
	private static final class Frame extends ByteArrayOutputStream {

		/** Bytes. A buffer which one large event has grown beyond this is not kept. */
		private static final int MAX_KEPT = 8 * 1024;

		Frame() {
			super(256);
		}

		void clear() {
			if (buf.length > MAX_KEPT) {
				buf = new byte[256];
			}
			count = 0;
		}
	}

	/** Begins every line of the data with the name of its field, see chapter 9.2.6 of the HTML standard. */
	private static final class DataLines extends OutputStream {

		private final ByteArrayOutputStream frame;
		private boolean afterReturn;

		DataLines(ByteArrayOutputStream frame) {
			this.frame = frame;
			frame.writeBytes(DATA);
		}

		@Override
		public void write(int b) {
			if (b == '\n' && afterReturn) {
				// the second half of one line end
				afterReturn = false;
				return;
			}
			afterReturn = b == '\r';
			if (b == '\n' || b == '\r') {
				frame.write('\n');
				frame.writeBytes(DATA);
			} else {
				frame.write(b);
			}
		}

		@Override
		public void write(byte[] bytes, int offset, int length) {
			int start = offset;
			int end = offset + length;
			for (int i = offset; i < end; i++) {
				byte b = bytes[i];
				if (b == '\n' || b == '\r') {
					frame.write(bytes, start, i - start);
					write(b);
					start = i + 1;
				} else {
					afterReturn = false;
				}
			}
			frame.write(bytes, start, end - start);
		}

		void end() {
			frame.write('\n');
		}
	}

	/** Puts the event into the frame. */
	private void format(OutboundSseEvent event) throws IOException {
		frame.clear();
		if (event.getComment() != null) {
			for (String line : LINE_END.split(event.getComment(), -1)) {
				field(frame, "", line);
			}
		}
		field(frame, "event", event.getName());
		if (event.getData() != null) {
			DataLines data = new DataLines(frame);
			MessageBodies.write(request.application.providers(), List.of(), event.getData(), event.getType(),
					event.getGenericType(), ResponseImpl.NO_ANNOTATIONS, event.getMediaType(), new Headers<>(), data,
					new HashMap<>());
			data.end();
		}
		field(frame, "id", event.getId());
		if (event.isReconnectDelaySet()) {
			field(frame, "retry", Long.toString(event.getReconnectDelay()));
		}
		frame.write('\n');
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
