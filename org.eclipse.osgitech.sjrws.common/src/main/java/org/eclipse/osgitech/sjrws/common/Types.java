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
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.NameBinding;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/** Reflection helpers. */
public final class Types {

	private static final String PRIORITY = "jakarta.annotation.Priority";

	private Types() {
	}

	/** Raw class of a type. Unresolved type variables become their bound. */
	public static Class<?> raw(Type type) {
		return switch (type) {
		case Class<?> c -> c;
		case ParameterizedType p -> (Class<?>) p.getRawType();
		case GenericArrayType a -> Array.newInstance(raw(a.getGenericComponentType()), 0).getClass();
		case TypeVariable<?> v -> raw(v.getBounds()[0]);
		case WildcardType w -> raw(w.getUpperBounds()[0]);
		default -> Object.class;
		};
	}

	/** The wrapper of a primitive type, other types as they are. */
	public static Class<?> box(Class<?> type) {
		return type.isPrimitive() ? MethodType.methodType(type).wrap().returnType() : type;
	}

	/** First type argument, {@code Object} if there is none. */
	public static Type argument(Type type) {
		return type instanceof ParameterizedType p && p.getActualTypeArguments().length > 0 ? p.getActualTypeArguments()[0]
				: Object.class;
	}

	/** The actual first type argument with which a class implements a generic interface or class. */
	public static Type argumentOf(Class<?> type, Class<?> generic) {
		Type found = find(type, generic, Map.of());
		return found == null ? Object.class : argument(found);
	}

	/** Replaces the type variables of a generic super class or interface with the types a class uses for them. */
	public static Type resolve(Type type, Class<?> context) {
		if (type instanceof Class<?>) {
			return type;
		}
		Map<TypeVariable<?>, Type> variables = new HashMap<>();
		collect(context, variables);
		return substitute(type, variables);
	}

	private static void collect(Type type, Map<TypeVariable<?>, Type> variables) {
		if (type == null || type == Object.class) {
			return;
		}
		Class<?> raw = raw(type);
		if (type instanceof ParameterizedType p) {
			TypeVariable<?>[] parameters = raw.getTypeParameters();
			for (int i = 0; i < parameters.length; i++) {
				variables.putIfAbsent(parameters[i], substitute(p.getActualTypeArguments()[i], variables));
			}
		}
		collect(raw.getGenericSuperclass(), variables);
		for (Type parent : raw.getGenericInterfaces()) {
			collect(parent, variables);
		}
	}

	private static Type substitute(Type type, Map<TypeVariable<?>, Type> variables) {
		if (type instanceof TypeVariable<?> v) {
			return variables.getOrDefault(v, v);
		}
		if (type instanceof ParameterizedType p) {
			Type[] arguments = p.getActualTypeArguments();
			boolean changed = false;
			for (int i = 0; i < arguments.length; i++) {
				Type replaced = substitute(arguments[i], variables);
				changed |= replaced != arguments[i];
				arguments[i] = replaced;
			}
			return changed ? new Parameterized(raw(p), arguments) : type;
		}
		return type;
	}

	private static Type find(Type type, Class<?> generic, Map<TypeVariable<?>, Type> variables) {
		if (type == null) {
			return null;
		}
		Class<?> raw = raw(type);
		if (!generic.isAssignableFrom(raw)) {
			return null;
		}
		Map<TypeVariable<?>, Type> known = new HashMap<>(variables);
		if (type instanceof ParameterizedType p) {
			TypeVariable<?>[] parameters = raw.getTypeParameters();
			for (int i = 0; i < parameters.length; i++) {
				known.put(parameters[i], resolve(p.getActualTypeArguments()[i], variables));
			}
		}
		if (raw == generic) {
			return type instanceof ParameterizedType p ? new Parameterized(raw,
					new Type[] { resolve(p.getActualTypeArguments()[0], variables) }) : type;
		}
		for (Type parent : raw.getGenericInterfaces()) {
			Type found = find(parent, generic, known);
			if (found != null) {
				return found;
			}
		}
		return find(raw.getGenericSuperclass(), generic, known);
	}

	private static Type resolve(Type type, Map<TypeVariable<?>, Type> variables) {
		return type instanceof TypeVariable<?> v ? variables.getOrDefault(v, raw(v)) : type;
	}

	/** A parameterized type created at runtime. */
	public record Parameterized(Class<?> raw, Type[] arguments) implements ParameterizedType {

		@Override
		public Type[] getActualTypeArguments() {
			return arguments.clone();
		}

		@Override
		public Type getRawType() {
			return raw;
		}

		@Override
		public Type getOwnerType() {
			return raw.getDeclaringClass();
		}

		@Override
		public String getTypeName() {
			return raw.getName() + Stream.of(arguments).map(Type::getTypeName).collect(Collectors.joining(", ", "<", ">"));
		}
	}

	/** Steps between a class and one of its super types, a large number for {@code Object}. */
	public static int distance(Class<?> type, Class<?> ancestor) {
		if (type == ancestor) {
			return 0;
		}
		if (ancestor == Object.class) {
			return 10_000;
		}
		int best = 5_000;
		Class<?> parent = type.getSuperclass();
		if (parent != null && ancestor.isAssignableFrom(parent)) {
			best = distance(parent, ancestor) + 1;
		}
		for (Class<?> i : type.getInterfaces()) {
			if (ancestor.isAssignableFrom(i)) {
				best = Math.min(best, distance(i, ancestor) + 1);
			}
		}
		return best;
	}

	/**
	 * Value of {@code @Priority}. The annotation is looked up by name, so that the annotation API
	 * is not needed at runtime. Without it the JVM leaves the annotation out.
	 */
	public static int priority(Class<?> type) {
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			for (Annotation annotation : c.getAnnotations()) {
				if (annotation.annotationType().getName().equals(PRIORITY)) {
					try {
						return (Integer) annotation.annotationType().getMethod("value").invoke(annotation);
					} catch (IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
						return Priorities.USER;
					}
				}
			}
		}
		return Priorities.USER;
	}

	/** Searches an annotation at the class, its super classes and its interfaces. */
	public static <A extends Annotation> A annotation(Class<?> type, Class<A> annotation) {
		if (type == null || type == Object.class) {
			return null;
		}
		A found = type.getAnnotation(annotation);
		if (found == null) {
			found = annotation(type.getSuperclass(), annotation);
		}
		for (Class<?> i : type.getInterfaces()) {
			if (found != null) {
				break;
			}
			found = annotation(i, annotation);
		}
		return found;
	}

	public static List<MediaType> consumes(Class<?> type) {
		Consumes consumes = annotation(type, Consumes.class);
		return consumes == null ? MediaTypes.ANY : MediaTypes.parseAll(consumes.value());
	}

	public static List<MediaType> produces(Class<?> type) {
		Produces produces = annotation(type, Produces.class);
		return produces == null ? MediaTypes.ANY : MediaTypes.parseAll(produces.value());
	}

	/** The annotations which are themselves annotated with {@link NameBinding}. */
	public static List<Class<? extends Annotation>> nameBindings(Annotation[] annotations) {
		List<Class<? extends Annotation>> result = null;
		for (Annotation annotation : annotations) {
			if (annotation.annotationType().isAnnotationPresent(NameBinding.class)) {
				if (result == null) {
					result = new ArrayList<>(2);
				}
				result.add(annotation.annotationType());
			}
		}
		return result == null ? List.of() : List.copyOf(result);
	}
}
