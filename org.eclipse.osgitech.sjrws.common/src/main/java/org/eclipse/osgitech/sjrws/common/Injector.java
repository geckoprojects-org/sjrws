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

import org.eclipse.osgitech.sjrws.spi.InjectionProvider;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider.Injection;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider.Lease;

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

	/** What happens with {@code @Inject}. */
	public enum Use {
		/** Not touched, because the instance was created by somebody else. */
		FOREIGN,
		/** The instance is used by one request and gets the values of it. */
		REQUEST,
		/** The instance is shared by all requests and gets proxies. */
		SHARED
	}

	private static final String INJECT = "jakarta.inject.Inject";
	private static final Resolver CONTEXT_ONLY = (element, type, genericType, annotations) -> null;

	private final ContextLookup fallback;
	private final InjectionProvider injections;

	public Injector(ContextLookup fallback) {
		this(fallback, null);
	}

	/** @param injections provides the values for {@code @Inject}, can be {@code null} */
	public Injector(ContextLookup fallback, InjectionProvider injections) {
		this.fallback = fallback;
		this.injections = injections;
	}

	/** Creates an instance outside of a request and injects its members. */
	public <T> T create(Class<T> type) {
		return plan(type, CONTEXT_ONLY, Use.SHARED).create(null);
	}

	/** Injects the {@code @Context} members. */
	public void inject(Object target) {
		plan(target.getClass(), CONTEXT_ONLY, Use.FOREIGN).inject(target, null);
	}

	/** Does all the reflection for a class once, so that creating instances is cheap. */
	public <T> Plan<T> plan(Class<T> type, Resolver resolver, Use use) {
		return new Plan<>(type, resolver, use);
	}

	private record Member(Field field, Method setter, Value value) {
	}

	/** Knows how to create and inject the instances of a class. */
	public final class Plan<T> {

		private final Class<T> type;
		private final List<Member> members = new ArrayList<>();
		private Constructor<?> constructor;
		private Value[] arguments;

		private Plan(Class<T> type, Resolver resolver, Use use) {
			this.type = type;
			for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
				for (Field field : c.getDeclaredFields()) {
					addField(field, resolver, use);
				}
				for (Method method : c.getDeclaredMethods()) {
					addMethod(method, resolver, use);
				}
			}
			findConstructor(resolver, use);
			if (constructor != null) {
				constructor.setAccessible(true);
			}
		}

		private void addField(Field field, Resolver resolver, Use use) {
			boolean injected = isInjected(field, use);
			if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) {
				if (injected) {
					throw new IllegalArgumentException("@Inject is not possible for the static or final field " + field);
				}
				return;
			}
			Value value = injected ? injectedValue(field, field.getDeclaringClass(), field.getType(), field.getGenericType(), use)
					: value(field, field.getType(), field.getGenericType(), field.getAnnotations(), resolver);
			if (value != null) {
				field.setAccessible(true);
				members.add(new Member(field, null, value));
			}
		}

		private void addMethod(Method method, Resolver resolver, Use use) {
			if (method.isBridge()) {
				return;
			}
			boolean injected = isInjected(method, use);
			if (method.getParameterCount() != 1 || Modifier.isStatic(method.getModifiers())) {
				if (injected) {
					throw new IllegalArgumentException("@Inject needs a method with one parameter which is not static: " + method);
				}
				return;
			}
			Value value = null;
			if (injected) {
				value = injectedValue(method.getParameters()[0], method.getDeclaringClass(), method.getParameterTypes()[0],
						method.getGenericParameterTypes()[0], use);
			} else if (method.getName().startsWith("set")) {
				value = value(method, method.getParameterTypes()[0], method.getGenericParameterTypes()[0],
						method.getAnnotations(), resolver);
			}
			if (value != null) {
				method.setAccessible(true);
				members.add(new Member(null, method, value));
			}
		}

		private void findConstructor(Resolver resolver, Use use) {
			for (Constructor<?> candidate : type.getDeclaredConstructors()) {
				if (isInjected(candidate, use)) {
					constructor = candidate;
					arguments = arguments(candidate, resolver, use, true);
					return;
				}
			}
			for (Constructor<?> candidate : type.getConstructors()) {
				if (constructor == null || candidate.getParameterCount() > constructor.getParameterCount()) {
					Value[] values = arguments(candidate, resolver, use, false);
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
		}

		/** @param injected whether parameters without another annotation are injected */
		private Value[] arguments(Constructor<?> candidate, Resolver resolver, Use use, boolean injected) {
			Parameter[] parameters = candidate.getParameters();
			Type[] genericTypes = candidate.getGenericParameterTypes();
			Value[] values = new Value[parameters.length];
			for (int i = 0; i < parameters.length; i++) {
				Type genericType = genericTypes.length == parameters.length ? genericTypes[i] : parameters[i].getType();
				values[i] = value(parameters[i], parameters[i].getType(), genericType, parameters[i].getAnnotations(), resolver);
				if (values[i] == null) {
					if (!injected) {
						return null;
					}
					values[i] = injectedValue(parameters[i], type, parameters[i].getType(), genericType, use);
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

	/** The annotation is found by its name, so that its API is not needed. */
	private static boolean isInjected(AnnotatedElement element, Use use) {
		if (use != Use.FOREIGN) {
			for (Annotation annotation : element.getAnnotations()) {
				if (annotation.annotationType().getName().equals(INJECT)) {
					return true;
				}
			}
		}
		return false;
	}

	private Value injectedValue(AnnotatedElement element, Class<?> owner, Class<?> type, Type genericType, Use use) {
		String place = "@Inject " + genericType.getTypeName() + " in " + owner.getName();
		if (injections == null) {
			throw new IllegalArgumentException(place + " cannot be used here. OSGi services can be injected into the classes of a "
					+ "server application with the bundle org.eclipse.osgitech.sjrws.inject");
		}
		if (use == Use.SHARED && !type.isInterface()) {
			throw new IllegalArgumentException(place + " is shared by all requests, so the type must be an interface");
		}
		Injection injection = injections.resolve(element, owner, type, genericType);
		if (use == Use.REQUEST) {
			return request -> request.value(injection);
		}
		Object proxy = proxy(type, place, (method, parameters) -> {
			Object value = ContextLookup.CURRENT.isBound() ? ContextLookup.CURRENT.get().value(injection) : null;
			if (value != null) {
				return method.invoke(value, parameters);
			}
			Lease lease = injection.acquire();
			try {
				return method.invoke(lease.value(), parameters);
			} finally {
				lease.release();
			}
		});
		return request -> proxy;
	}

	/** Calls a method of a value which is only known at that time. */
	@FunctionalInterface
	private interface Call {
		Object invoke(Method method, Object[] parameters) throws Throwable;
	}

	private static Object proxy(Class<?> type, String description, Call call) {
		InvocationHandler handler = (proxy, method, parameters) -> {
			if (method.getDeclaringClass() == Object.class) {
				return switch (method.getName()) {
				case "equals" -> proxy == parameters[0];
				case "hashCode" -> System.identityHashCode(proxy);
				default -> description;
				};
			}
			try {
				return call.invoke(method, parameters);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		};
		ClassLoader loader = type.getClassLoader() == null ? Injector.class.getClassLoader() : type.getClassLoader();
		return Proxy.newProxyInstance(loader, new Class<?>[] { type }, handler);
	}

	/** The value itself for classes, a proxy for interfaces. */
	public Value contextValue(Class<?> type, Type genericType) {
		if (!type.isInterface()) {
			return request -> lookup(type);
		}
		// jakarta.inject.Provider without a dependency to it, java.util.function.Supplier for symmetry
		boolean provider = type.getName().equals("jakarta.inject.Provider") || type.getName().equals("java.util.function.Supplier");
		Class<?> wanted = provider ? Types.raw(Types.argument(genericType)) : type;
		Object proxy = proxy(type, "@Context " + type.getName(), (method, parameters) -> {
			Object value = lookup(wanted);
			if (provider) {
				return value;
			}
			if (value == null) {
				throw new IllegalStateException("There is no " + type.getName() + " outside of a request");
			}
			return method.invoke(value, parameters);
		});
		return request -> proxy;
	}

	private Object lookup(Class<?> type) {
		Object value = ContextLookup.CURRENT.isBound() ? ContextLookup.CURRENT.get().lookup(type) : null;
		return value == null ? fallback.lookup(type) : value;
	}
}
