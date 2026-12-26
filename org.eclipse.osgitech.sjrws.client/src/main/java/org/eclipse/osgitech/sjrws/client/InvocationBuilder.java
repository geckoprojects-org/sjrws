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

import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.Headers;

import jakarta.ws.rs.client.AsyncInvoker;
import jakarta.ws.rs.client.CompletionStageRxInvoker;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.RxInvoker;
import jakarta.ws.rs.client.RxInvokerProvider;
import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;

final class InvocationBuilder implements Invocation.Builder {

	private final ClientImpl client;
	private final Config config;
	private final URI uri;
	private final Headers<Object> headers = new Headers<>();
	private final Map<String, Object> properties = new HashMap<>();

	InvocationBuilder(ClientImpl client, Config config, URI uri) {
		this.client = client;
		this.config = config;
		this.uri = uri;
	}

	@Override
	public InvocationImpl build(String method) {
		return build(method, null);
	}

	@Override
	public InvocationImpl build(String method, Entity<?> entity) {
		if (method == null) {
			throw new IllegalArgumentException("The method is null");
		}
		Headers<Object> copy = new Headers<>();
		headers.forEach(copy::addAll);
		return new InvocationImpl(client, config, uri, method, copy, entity, new HashMap<>(properties));
	}

	@Override
	public Invocation buildGet() {
		return build("GET");
	}

	@Override
	public Invocation buildDelete() {
		return build("DELETE");
	}

	@Override
	public Invocation buildPost(Entity<?> entity) {
		return build("POST", entity);
	}

	@Override
	public Invocation buildPut(Entity<?> entity) {
		return build("PUT", entity);
	}

	@Override
	public AsyncInvoker async() {
		return proxy(AsyncInvoker.class, Invoker.Result.FUTURE);
	}

	@Override
	public CompletionStageRxInvoker rx() {
		return proxy(CompletionStageRxInvoker.class, Invoker.Result.STAGE);
	}

	private <T> T proxy(Class<T> type, Invoker.Result result) {
		return type.cast(Proxy.newProxyInstance(InvocationBuilder.class.getClassLoader(), new Class<?>[] { type },
				new Invoker(this, client.executor(), result)));
	}

	@Override
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public <T extends RxInvoker> T rx(Class<T> type) {
		if (type == CompletionStageRxInvoker.class) {
			return (T) rx();
		}
		return client.with(config, runtime -> {
			for (RxInvokerProvider provider : runtime.rxInvokerProviders()) {
				if (provider.isProviderFor(type)) {
					return (T) provider.getRxInvoker(this, client.executor());
				}
			}
			throw new IllegalStateException("There is no provider for " + type.getName());
		});
	}

	@Override
	public Invocation.Builder accept(String... types) {
		headers.addAll(HttpHeaders.ACCEPT, (Object[]) types);
		return this;
	}

	@Override
	public Invocation.Builder accept(MediaType... types) {
		headers.addAll(HttpHeaders.ACCEPT, (Object[]) types);
		return this;
	}

	@Override
	public Invocation.Builder acceptLanguage(Locale... locales) {
		headers.addAll(HttpHeaders.ACCEPT_LANGUAGE, (Object[]) locales);
		return this;
	}

	@Override
	public Invocation.Builder acceptLanguage(String... locales) {
		headers.addAll(HttpHeaders.ACCEPT_LANGUAGE, (Object[]) locales);
		return this;
	}

	@Override
	public Invocation.Builder acceptEncoding(String... encodings) {
		headers.addAll(HttpHeaders.ACCEPT_ENCODING, (Object[]) encodings);
		return this;
	}

	@Override
	public Invocation.Builder cookie(Cookie cookie) {
		headers.add(HttpHeaders.COOKIE, cookie);
		return this;
	}

	@Override
	public Invocation.Builder cookie(String name, String value) {
		return cookie(new Cookie.Builder(name).value(value).build());
	}

	@Override
	public Invocation.Builder cacheControl(CacheControl cacheControl) {
		headers.add(HttpHeaders.CACHE_CONTROL, cacheControl);
		return this;
	}

	@Override
	public Invocation.Builder header(String name, Object value) {
		if (value == null) {
			headers.remove(name);
		} else {
			headers.add(name, value);
		}
		return this;
	}

	@Override
	public Invocation.Builder headers(MultivaluedMap<String, Object> values) {
		headers.clear();
		if (values != null) {
			values.forEach(headers::addAll);
		}
		return this;
	}

	@Override
	public Invocation.Builder property(String name, Object value) {
		if (value == null) {
			properties.remove(name);
		} else {
			properties.put(name, value);
		}
		return this;
	}

	@Override
	public Response get() {
		return method("GET");
	}

	@Override
	public <T> T get(Class<T> type) {
		return method("GET", type);
	}

	@Override
	public <T> T get(GenericType<T> type) {
		return method("GET", type);
	}

	@Override
	public Response put(Entity<?> entity) {
		return method("PUT", entity);
	}

	@Override
	public <T> T put(Entity<?> entity, Class<T> type) {
		return method("PUT", entity, type);
	}

	@Override
	public <T> T put(Entity<?> entity, GenericType<T> type) {
		return method("PUT", entity, type);
	}

	@Override
	public Response post(Entity<?> entity) {
		return method("POST", entity);
	}

	@Override
	public <T> T post(Entity<?> entity, Class<T> type) {
		return method("POST", entity, type);
	}

	@Override
	public <T> T post(Entity<?> entity, GenericType<T> type) {
		return method("POST", entity, type);
	}

	@Override
	public Response delete() {
		return method("DELETE");
	}

	@Override
	public <T> T delete(Class<T> type) {
		return method("DELETE", type);
	}

	@Override
	public <T> T delete(GenericType<T> type) {
		return method("DELETE", type);
	}

	@Override
	public Response head() {
		return method("HEAD");
	}

	@Override
	public Response options() {
		return method("OPTIONS");
	}

	@Override
	public <T> T options(Class<T> type) {
		return method("OPTIONS", type);
	}

	@Override
	public <T> T options(GenericType<T> type) {
		return method("OPTIONS", type);
	}

	@Override
	public Response trace() {
		return method("TRACE");
	}

	@Override
	public <T> T trace(Class<T> type) {
		return method("TRACE", type);
	}

	@Override
	public <T> T trace(GenericType<T> type) {
		return method("TRACE", type);
	}

	@Override
	public Response method(String name) {
		return build(name).invoke();
	}

	@Override
	public <T> T method(String name, Class<T> type) {
		return build(name).invoke(type);
	}

	@Override
	public <T> T method(String name, GenericType<T> type) {
		return build(name).invoke(type);
	}

	@Override
	public Response method(String name, Entity<?> entity) {
		return build(name, entity).invoke();
	}

	@Override
	public <T> T method(String name, Entity<?> entity, Class<T> type) {
		return build(name, entity).invoke(type);
	}

	@Override
	public <T> T method(String name, Entity<?> entity, GenericType<T> type) {
		return build(name, entity).invoke(type);
	}
}
