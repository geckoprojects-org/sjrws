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

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.common.ContextLookup;
import org.eclipse.osgitech.sjrws.common.HeaderDelegates;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.CompletionCallback;
import jakarta.ws.rs.container.ConnectionCallback;
import jakarta.ws.rs.container.TimeoutHandler;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import jakarta.ws.rs.core.Response.Status;

/** State of a suspended request. */
final class AsyncResponseImpl implements AsyncResponse {

	private static final Logger LOG = System.getLogger(AsyncResponseImpl.class.getName());

	private enum State {
		SUSPENDED, RESUMED, CANCELLED, DISCONNECTED
	}

	private final ServerRequest request;
	/** Registered by any thread while another one completes the request. */
	private final List<ConnectionCallback> connectionCallbacks = new CopyOnWriteArrayList<>();
	private State state = State.SUSPENDED;
	private TimeoutHandler timeoutHandler;
	private Future<?> timeout;

	/** The timeout of the server, {@code null} if there is none or the application has set its own. */
	private SuspendTimer.Entry serverTimeout;

	/** Counts the timeouts which were set, to ignore those which are no longer valid. */
	private int timeoutGeneration;

	/** Seconds of the timeout of the server, 0 once the application has set its own. */
	private int defaultTimeout;

	/**
	 * @param timeoutSeconds applies until the application sets a timeout, 0 for none. A request which is
	 *                       never resumed would otherwise keep its connection and its memory for ever
	 */
	AsyncResponseImpl(ServerRequest request, int timeoutSeconds) {
		this.request = request;
		if (timeoutSeconds > 0) {
			int generation = timeoutGeneration;
			serverTimeout = request.server.suspendTimer().add(() -> timedOut(generation));
			defaultTimeout = timeoutSeconds;
		}
	}

	/** Called with the lock. */
	private void cancelTimeout() {
		if (timeout != null) {
			timeout.cancel(false);
		}
		if (serverTimeout != null) {
			request.server.suspendTimer().cancel(serverTimeout);
			serverTimeout = null;
		}
	}

	/** The client closed the connection, so there is nobody to answer. */
	void clientGone() {
		change(State.DISCONNECTED);
	}

	private synchronized boolean change(State newState) {
		if (state != State.SUSPENDED) {
			return false;
		}
		state = newState;
		cancelTimeout();
		return true;
	}

	@Override
	public boolean resume(Object response) {
		if (response instanceof Throwable failure) {
			return resume(failure);
		}
		if (!change(State.RESUMED)) {
			return false;
		}
		request.application.complete(request, response, null);
		return true;
	}

	@Override
	public boolean resume(Throwable failure) {
		if (!change(State.RESUMED)) {
			return false;
		}
		request.application.complete(request, null, failure);
		return true;
	}

	@Override
	public boolean cancel() {
		return cancelled(null);
	}

	@Override
	public boolean cancel(int retryAfter) {
		return cancelled(retryAfter);
	}

	@Override
	public boolean cancel(Date retryAfter) {
		return cancelled(HeaderDelegates.formatDate(retryAfter));
	}

	private boolean cancelled(Object retryAfter) {
		if (!change(State.CANCELLED)) {
			return isCancelled();
		}
		ResponseBuilder response = Response.status(Status.SERVICE_UNAVAILABLE);
		if (retryAfter != null) {
			response.header(HttpHeaders.RETRY_AFTER, retryAfter);
		}
		request.application.complete(request, response.build(), null);
		return true;
	}

	@Override
	public synchronized boolean isSuspended() {
		return state == State.SUSPENDED;
	}

	@Override
	public synchronized boolean isCancelled() {
		return state == State.CANCELLED;
	}

	@Override
	public synchronized boolean isDone() {
		return state != State.SUSPENDED;
	}

	@Override
	public synchronized boolean setTimeout(long time, TimeUnit unit) {
		if (state != State.SUSPENDED) {
			return false;
		}
		cancelTimeout();
		int generation = ++timeoutGeneration;
		defaultTimeout = 0;
		// the scheduler of the common pool only starts the thread, so it is never blocked
		timeout = time <= NO_TIMEOUT ? null
				: ForkJoinPool.commonPool().schedule(() -> Thread.startVirtualThread(() -> timedOut(generation)), time, unit);
		return true;
	}

	private void timedOut(int generation) {
		TimeoutHandler handler;
		int byDefault;
		synchronized (this) {
			if (generation != timeoutGeneration || state != State.SUSPENDED) {
				return;
			}
			handler = timeoutHandler;
			byDefault = defaultTimeout;
		}
		if (handler != null) {
			try {
				// the handler runs in a thread of its own and may use what was injected with @Context
				ScopedValue.where(ContextLookup.CURRENT, request).run(() -> handler.handleTimeout(this));
			} catch (RuntimeException e) {
				resume(e);
				return;
			}
		}
		synchronized (this) {
			if (generation != timeoutGeneration || state != State.SUSPENDED) {
				return;
			}
		}
		if (byDefault > 0 && handler == null) {
			// before the response, whose client may act on it at once
			LOG.log(Level.WARNING, ApplicationHandler.suspendedTooLong(request, byDefault) + " Resume every AsyncResponse, "
					+ "give it a timeout with setTimeout, or change " + ServerOptions.SUSPEND_TIMEOUT);
		}
		resume(new ServiceUnavailableException());
	}

	@Override
	public synchronized void setTimeoutHandler(TimeoutHandler handler) {
		timeoutHandler = handler;
	}

	@Override
	public Collection<Class<?>> register(Class<?> callback) {
		return register(request.application.create(callback, request));
	}

	@Override
	public Map<Class<?>, Collection<Class<?>>> register(Class<?> callback, Class<?>... callbacks) {
		Map<Class<?>, Collection<Class<?>>> result = new HashMap<>();
		result.put(callback, register(callback));
		for (Class<?> c : callbacks) {
			result.put(c, register(c));
		}
		return result;
	}

	@Override
	public Collection<Class<?>> register(Object callback) {
		if (callback == null) {
			throw new NullPointerException("callback");
		}
		List<Class<?>> result = new ArrayList<>(2);
		if (callback instanceof CompletionCallback completion) {
			request.completionCallbacks.add(completion);
			result.add(CompletionCallback.class);
		}
		if (callback instanceof ConnectionCallback connection) {
			connectionCallbacks.add(connection);
			result.add(ConnectionCallback.class);
		}
		return result;
	}

	@Override
	public Map<Class<?>, Collection<Class<?>>> register(Object callback, Object... callbacks) {
		Map<Class<?>, Collection<Class<?>>> result = new HashMap<>();
		result.put(callback.getClass(), register(callback));
		for (Object c : callbacks) {
			result.put(c.getClass(), register(c));
		}
		return result;
	}

	/** Tells the application that the client is gone. A failing callback must not stop the others. */
	void disconnected() {
		for (ConnectionCallback callback : connectionCallbacks) {
			try {
				callback.onDisconnect(this);
			} catch (RuntimeException e) {
				LOG.log(Level.WARNING, "A connection callback failed. The request is completed nevertheless, "
						+ "but the callback may not have cleaned up. Correct the callback", e);
			}
		}
	}
}
