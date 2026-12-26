/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Context;

/**
 * Creates instances and injects their members.
 * <p>
 * {@code @Context} interfaces are injected as a small proxy which looks the value up on every
 * call. So one instance can serve concurrent requests, and one OSGi service can belong to
 * several applications.
 */
public final class Injector {

	/** Computes the value of a member or parameter for a request. */
	@FunctionalInterface
	public interface Value {
		Object get(ContextLookup request);
	}

	/** Finds the values for everything which is not annotated with {@code @Context}. */
	@FunctionalInterface
	public interface Resolver {

		/** @return {@code null} if the element is not to be injected */
		Value resolve(AnnotatedElement element, Class<?> type, Type genericType, Annotation[] annotations);
	}

	private static final Resolver CONTEXT_ONLY = (element, type, genericType, annotations) -> null;

	private final ContextLookup fallback;

	public Injector(ContextLookup fallback) {
		this.fallback = fallback;
	}

	/** Creates an instance outside of a request and injects its {@code @Context} members. */
	public <T> T create(Class<T> type) {
		return plan(type, CONTEXT_ONLY).create(null);
	}

	/** Injects the {@code @Context} members. */
	public void inject(Object target) {
		plan(target.getClass(), CONTEXT_ONLY).inject(target, null);
	}

	/** Does all the reflection for a class once, so that creating instances is cheap. */
	public <T> Plan<T> plan(Class<T> type, Resolver resolver) {
		return new Plan<>(type, resolver);
	}

	private record Member(Field field, Method setter, Value value) {
	}

	/** Knows how to create and inject the instances of a class. */
	public final class Plan<T> {

		private final Class<T> type;
		private final List<Member> members = new ArrayList<>();
		private Constructor<?> constructor;
		private Value[] arguments;

		private Plan(Class<T> type, Resolver resolver) {
			this.type = type;
			for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
				for (Field field : c.getDeclaredFields()) {
					if (!Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers())) {
						Value value = value(field, field.getType(), field.getGenericType(), field.getAnnotations(), resolver);
						if (value != null) {
							field.setAccessible(true);
							members.add(new Member(field, null, value));
						}
					}
				}
				for (Method method : c.getDeclaredMethods()) {
					if (method.getParameterCount() == 1 && !Modifier.isStatic(method.getModifiers())
							&& method.getName().startsWith("set") && !method.isBridge()) {
						Value value = value(method, method.getParameterTypes()[0], method.getGenericParameterTypes()[0],
								method.getAnnotations(), resolver);
						if (value != null) {
							method.setAccessible(true);
							members.add(new Member(null, method, value));
						}
					}
				}
			}
			for (Constructor<?> candidate : type.getConstructors()) {
				if (constructor == null || candidate.getParameterCount() > constructor.getParameterCount()) {
					Value[] values = arguments(candidate, resolver);
					if (values != null) {
						constructor = candidate;
						arguments = values;
					}
				}
			}
			if (constructor == null && !type.isInterface()) {
				try {
					constructor = type.getDeclaredConstructor();
					arguments = new Value[0];
				} catch (NoSuchMethodException e) {
					// only a problem if an instance has to be created
				}
			}
			if (constructor != null) {
				constructor.setAccessible(true);
			}
		}

		private Value[] arguments(Constructor<?> candidate, Resolver resolver) {
			Parameter[] parameters = candidate.getParameters();
			Type[] genericTypes = candidate.getGenericParameterTypes();
			Value[] values = new Value[parameters.length];
			for (int i = 0; i < parameters.length; i++) {
				Type genericType = genericTypes.length == parameters.length ? genericTypes[i] : parameters[i].getType();
				values[i] = value(parameters[i], parameters[i].getType(), genericType, parameters[i].getAnnotations(), resolver);
				if (values[i] == null) {
					return null;
				}
			}
			return values;
		}

		/** Tells whether an instance can be created. */
		public boolean creatable() {
			return constructor != null && !Modifier.isAbstract(type.getModifiers());
		}

		public T create(ContextLookup request) {
			if (!creatable()) {
				throw new ProcessingException(type.getName() + " has no suitable constructor");
			}
			try {
				Object[] values = new Object[arguments.length];
				for (int i = 0; i < values.length; i++) {
					values[i] = arguments[i].get(request);
				}
				T instance = type.cast(constructor.newInstance(values));
				inject(instance, request);
				return instance;
			} catch (InvocationTargetException e) {
				throw unchecked(e.getCause());
			} catch (ReflectiveOperationException e) {
				throw new ProcessingException("Cannot create an instance of " + type.getName(), e);
			}
		}

		public void inject(Object target, ContextLookup request) {
			try {
				for (Member member : members) {
					Object value = member.value().get(request);
					if (member.field() != null) {
						if (value != null || !member.field().getType().isPrimitive()) {
							member.field().set(target, value);
						}
					} else {
						member.setter().invoke(target, value);
					}
				}
			} catch (InvocationTargetException e) {
				throw unchecked(e.getCause());
			} catch (ReflectiveOperationException e) {
				throw new ProcessingException("Cannot inject into " + type.getName(), e);
			}
		}
	}

	public static RuntimeException unchecked(Throwable cause) {
		if (cause instanceof Error error) {
			throw error;
		}
		return cause instanceof RuntimeException e ? e : new ProcessingException(cause);
	}

	private Value value(AnnotatedElement element, Class<?> type, Type genericType, Annotation[] annotations,
			Resolver resolver) {
		return element.isAnnotationPresent(Context.class) ? contextValue(type, genericType)
				: resolver.resolve(element, type, genericType, annotations);
	}

	/** The value itself for classes, a proxy for interfaces. */
	public Value contextValue(Class<?> type, Type genericType) {
		if (!type.isInterface()) {
			return request -> lookup(type);
		}
		// jakarta.inject.Provider without a dependency to it, java.util.function.Supplier for symmetry
		boolean provider = type.getName().equals("jakarta.inject.Provider") || type.getName().equals("java.util.function.Supplier");
		Class<?> wanted = provider ? Types.raw(Types.argument(genericType)) : type;
		InvocationHandler handler = (proxy, method, parameters) -> {
			if (method.getDeclaringClass() == Object.class) {
				return switch (method.getName()) {
				case "equals" -> proxy == parameters[0];
				case "hashCode" -> System.identityHashCode(proxy);
				default -> "@Context " + type.getName();
				};
			}
			Object value = lookup(wanted);
			if (provider) {
				return value;
			}
			if (value == null) {
				throw new IllegalStateException("There is no " + type.getName() + " outside of a request");
			}
			try {
				return method.invoke(value, parameters);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		};
		ClassLoader loader = type.getClassLoader() == null ? Injector.class.getClassLoader() : type.getClassLoader();
		Object proxy = Proxy.newProxyInstance(loader, new Class<?>[] { type }, handler);
		return request -> proxy;
	}

	private Object lookup(Class<?> type) {
		Object value = ContextLookup.CURRENT.isBound() ? ContextLookup.CURRENT.get().lookup(type) : null;
		return value == null ? fallback.lookup(type) : value;
	}
}
