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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import org.gecko.sjrws.common.Types;

import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.InvocationCallback;
import jakarta.ws.rs.client.SyncInvoker;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.Response;

/**
 * Implements all asynchronous invokers. Their many methods only differ in the HTTP method and in
 * the arguments, which can be told apart by their types.
 */
public final class Invoker implements InvocationHandler {

	/** Conversion to the return type of the invoker. */
	public interface Result {
		Result FUTURE = (call, executor) -> executor.submit(call::get);
		/**
		 * Not {@link CompletableFuture#supplyAsync}: cancelling its result leaves the task running, and
		 * the request would wait for a response nobody wants any more. Here the task is cancelled with
		 * the stage, which interrupts its thread and so ends the request.
		 */
		Result STAGE = (call, executor) -> {
			CompletableFuture<Object> stage = new CompletableFuture<>();
			Future<?> task = executor.submit(() -> {
				try {
					Object value = call.get();
					if (!stage.complete(value) && value instanceof Response unwanted) {
						unwanted.close();
					}
				} catch (Throwable e) {
					// as supplyAsync reports it, so that dependent stages see the same as before
					stage.completeExceptionally(e instanceof CompletionException ? e : new CompletionException(e));
				}
			});
			stage.whenComplete((value, error) -> {
				if (stage.isCancelled()) {
					task.cancel(true);
				}
			});
			return stage;
		};

		Object start(Supplier<Object> call, ExecutorService executor);
	}

	private final SyncInvoker invoker;
	private final ExecutorService executor;
	private final Result result;

	Invoker(SyncInvoker invoker, ExecutorService executor, Result result) {
		this.invoker = invoker;
		this.executor = executor;
		this.result = result;
	}

	/** Creates an invoker of the given type. */
	public static <T> T create(Class<T> type, SyncInvoker invoker, ExecutorService executor, Result result) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
				new Invoker(invoker, executor, result)));
	}

	@Override
	public Object invoke(Object proxy, Method method, Object[] arguments) {
		if (method.getDeclaringClass() == Object.class) {
			return switch (method.getName()) {
			case "equals" -> proxy == arguments[0];
			case "hashCode" -> System.identityHashCode(proxy);
			default -> method.getReturnType() == String.class ? "Invoker" : null;
			};
		}
		String httpMethod = method.getName().equals("method") ? null : method.getName().toUpperCase(Locale.ROOT);
		Entity<?> entity = null;
		GenericType<?> type = new GenericType<>(Response.class);
		InvocationCallback<Object> callback = null;
		for (Object argument : arguments == null ? new Object[0] : arguments) {
			switch (argument) {
			case String s -> httpMethod = s;
			case Entity<?> e -> entity = e;
			case Class<?> c -> type = new GenericType<>(c);
			case GenericType<?> g -> type = g;
			case InvocationCallback<?> c -> {
				callback = callback(c);
				type = new GenericType<>(Types.argumentOf(c.getClass(), InvocationCallback.class));
			}
			case null, default -> {
				// an entity or a type can be null
			}
			}
		}
		String name = httpMethod;
		Entity<?> body = entity;
		GenericType<?> responseType = type;
		InvocationCallback<Object> listener = callback;
		return result.start(() -> call(listener, () -> body == null ? invoker.method(name, responseType)
				: invoker.method(name, body, responseType)), executor);
	}

	@SuppressWarnings("unchecked")
	static InvocationCallback<Object> callback(InvocationCallback<?> callback) {
		return (InvocationCallback<Object>) callback;
	}

	static <T> T call(InvocationCallback<? super T> callback, Supplier<T> call) {
		T value;
		try {
			value = call.get();
		} catch (RuntimeException e) {
			if (callback != null) {
				callback.failed(e);
			}
			throw e;
		}
		if (callback != null) {
			callback.completed(value);
		}
		return value;
	}
}
