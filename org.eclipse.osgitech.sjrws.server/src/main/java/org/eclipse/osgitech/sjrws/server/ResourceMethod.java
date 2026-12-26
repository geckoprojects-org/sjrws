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

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.List;

import org.eclipse.osgitech.sjrws.common.Injector.Value;

import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.WriterInterceptor;

/** A resource method, sub-resource method or sub-resource locator. */
public final class ResourceMethod {

	/** How the response is created. */
	enum Kind {
		SYNCHRONOUS, SUSPENDED, EVENT_STREAM
	}

	/** Filters and interceptors in the order of their execution. */
	record Chain(List<ContainerRequestFilter> requestFilters, List<ContainerResponseFilter> responseFilters,
			List<ReaderInterceptor> readerInterceptors, List<WriterInterceptor> writerInterceptors) {
	}

	private final String httpMethod;
	private final Class<?> resourceClass;
	private final Method method;
	private final PathPattern pattern;
	private final List<MediaType> consumes;
	private final List<MediaType> produces;
	private final List<Class<? extends Annotation>> nameBindings;

	/** Everything below is set by the {@link ApplicationHandler} before the method is used. */
	Chain chain;
	Value[] arguments;
	Kind kind = Kind.SYNCHRONOUS;
	Type entityType;
	Annotation[] annotations;
	AsyncReturnAdapter asyncReturn;

	ResourceMethod(String httpMethod, Class<?> resourceClass, Method method, PathPattern pattern, List<MediaType> consumes,
			List<MediaType> produces, List<Class<? extends Annotation>> nameBindings) {
		this.httpMethod = httpMethod;
		this.resourceClass = resourceClass;
		this.method = method;
		this.pattern = pattern;
		this.consumes = consumes;
		this.produces = produces;
		this.nameBindings = nameBindings;
	}

	/** HTTP method, {@code null} for a sub-resource locator. */
	public String httpMethod() {
		return httpMethod;
	}

	public Class<?> resourceClass() {
		return resourceClass;
	}

	public Method method() {
		return method;
	}

	public PathPattern pattern() {
		return pattern;
	}

	/** Accepted media types, empty if they are not restricted. */
	public List<MediaType> consumes() {
		return consumes;
	}

	/** Produced media types, empty if they are not declared. */
	public List<MediaType> produces() {
		return produces;
	}

	public List<Class<? extends Annotation>> nameBindings() {
		return nameBindings;
	}
}
