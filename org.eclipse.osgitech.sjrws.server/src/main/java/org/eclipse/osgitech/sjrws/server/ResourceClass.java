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
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.osgitech.sjrws.common.MediaTypes;
import org.eclipse.osgitech.sjrws.common.Types;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/** The model of a root resource class or a sub-resource class. */
public final class ResourceClass {

	private final Class<?> type;
	private final PathPattern pattern;
	private final List<ResourceMethod> resourceMethods = new ArrayList<>();
	private final List<ResourceMethod> subResourceMethods = new ArrayList<>();
	private final InstanceProvider instances;

	/** The shared instance whose members are already injected. */
	volatile Object injected;

	private ResourceClass(Class<?> type, PathPattern pattern, InstanceProvider instances) {
		this.type = type;
		this.pattern = pattern;
		this.instances = instances;
	}

	/** Tells whether the class is a root resource class. */
	public static boolean isRoot(Class<?> type) {
		return Types.annotation(type, Path.class) != null;
	}

	/**
	 * Analyses a class.
	 *
	 * @param instances provides the instances, {@code null} to create one for each request
	 * @throws IllegalArgumentException if the annotations of the class are not valid
	 */
	public static ResourceClass of(Class<?> type, InstanceProvider instances) {
		Path path = Types.annotation(type, Path.class);
		ResourceClass result = new ResourceClass(type, path == null ? null : new PathPattern(path.value(), true), instances);
		Consumes consumes = Types.annotation(type, Consumes.class);
		Produces produces = Types.annotation(type, Produces.class);
		Set<Class<? extends Annotation>> classBindings = hierarchyBindings(type);
		Set<String> signatures = new LinkedHashSet<>();
		for (Method method : type.getMethods()) {
			if (method.isBridge() || Modifier.isStatic(method.getModifiers()) || method.getDeclaringClass() == Object.class) {
				continue;
			}
			Method annotated = annotated(method, type);
			if (annotated == null) {
				continue;
			}
			String httpMethod = httpMethod(annotated);
			Path methodPath = annotated.getAnnotation(Path.class);
			if (httpMethod == null && methodPath == null || !signatures.add(signature(method))) {
				continue;
			}
			Consumes c = annotated.getAnnotation(Consumes.class) == null ? consumes : annotated.getAnnotation(Consumes.class);
			Produces p = annotated.getAnnotation(Produces.class) == null ? produces : annotated.getAnnotation(Produces.class);
			Set<Class<? extends Annotation>> bindings = new LinkedHashSet<>(classBindings);
			// the implementing method can carry a binding while the REST annotations are on the declaration
			bindings.addAll(Types.nameBindings(method.getAnnotations()));
			for (Class<?> owner = type; owner != null && owner != Object.class; owner = owner.getSuperclass()) {
				addDeclaredBindings(owner, method, bindings);
			}
			ResourceMethod model = new ResourceMethod(httpMethod, type, method,
					new PathPattern(methodPath == null ? null : methodPath.value(), httpMethod == null), types(c == null ? null : c.value()),
					types(p == null ? null : p.value()), List.copyOf(bindings));
			model.annotations = annotated.getAnnotations();
			if (httpMethod != null && model.pattern().template().isEmpty()) {
				result.resourceMethods.add(model);
			} else {
				result.subResourceMethods.add(model);
			}
		}
		// reflection does not return the methods in a defined order
		result.resourceMethods.sort(Comparator.comparing(m -> signature(m.method())));
		result.subResourceMethods.sort(Comparator.comparing(ResourceMethod::pattern)
				.thenComparing(m -> m.httpMethod() == null).thenComparing(m -> signature(m.method())));
		return result;
	}

	/**
	 * The name bindings of a class, its superclasses and all their interfaces. The specification does not
	 * inherit class annotations, but a binding that is dropped silently would switch off a security filter.
	 */
	static Set<Class<? extends Annotation>> hierarchyBindings(Class<?> type) {
		Set<Class<? extends Annotation>> result = new LinkedHashSet<>();
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			result.addAll(Types.nameBindings(c.getAnnotations()));
			addInterfaceBindings(c, result);
		}
		return result;
	}

	private static void addInterfaceBindings(Class<?> type, Set<Class<? extends Annotation>> result) {
		for (Class<?> i : type.getInterfaces()) {
			result.addAll(Types.nameBindings(i.getAnnotations()));
			addInterfaceBindings(i, result);
		}
	}

	/** Adds the bindings of every declaration of the method in the class and its interfaces. */
	private static void addDeclaredBindings(Class<?> type, Method method, Set<Class<? extends Annotation>> result) {
		for (Method candidate : type.getDeclaredMethods()) {
			if (candidate.getName().equals(method.getName()) && candidate.getParameterCount() == method.getParameterCount()
					&& !candidate.isBridge() && !Modifier.isPrivate(candidate.getModifiers()) && overrides(method, candidate)) {
				result.addAll(Types.nameBindings(candidate.getAnnotations()));
			}
		}
		for (Class<?> i : type.getInterfaces()) {
			addDeclaredBindings(i, method, result);
		}
	}

	private static List<MediaType> types(String[] values) {
		return values == null ? List.of() : MediaTypes.parseAll(values);
	}

	private static String signature(Method method) {
		StringBuilder sb = new StringBuilder(method.getName());
		for (Class<?> parameter : method.getParameterTypes()) {
			sb.append(',').append(parameter.getName());
		}
		return sb.toString();
	}

	static String httpMethod(Method method) {
		for (Annotation annotation : method.getAnnotations()) {
			HttpMethod httpMethod = annotation.annotationType().getAnnotation(HttpMethod.class);
			if (httpMethod != null) {
				return httpMethod.value();
			}
		}
		return null;
	}

	/** The method which has the annotations: itself, or the one it overrides or implements (chapter 3.6). */
	static Method annotated(Method method, Class<?> type) {
		if (hasRestAnnotations(method)) {
			return method;
		}
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			Method found = find(c, method);
			if (found != null) {
				return found;
			}
		}
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			Method found = findInInterfaces(c, method);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	private static Method findInInterfaces(Class<?> type, Method method) {
		for (Class<?> i : type.getInterfaces()) {
			Method found = find(i, method);
			if (found == null) {
				found = findInInterfaces(i, method);
			}
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	private static Method find(Class<?> type, Method method) {
		for (Method candidate : type.getDeclaredMethods()) {
			if (candidate.getName().equals(method.getName()) && candidate.getParameterCount() == method.getParameterCount()
					&& !candidate.isBridge() && !Modifier.isPrivate(candidate.getModifiers())
					&& overrides(method, candidate) && hasRestAnnotations(candidate)) {
				return candidate;
			}
		}
		return null;
	}

	/** Compares the parameters. A generic declaration can have more general types than the implementation. */
	private static boolean overrides(Method method, Method declaration) {
		Class<?>[] parameters = method.getParameterTypes();
		Class<?>[] declared = declaration.getParameterTypes();
		for (int i = 0; i < parameters.length; i++) {
			if (parameters[i] != declared[i] && !(declaration.getGenericParameterTypes()[i] != declared[i]
					&& declared[i].isAssignableFrom(parameters[i]))) {
				return false;
			}
		}
		return true;
	}

	private static boolean hasRestAnnotations(Method method) {
		for (Annotation annotation : method.getAnnotations()) {
			Class<? extends Annotation> type = annotation.annotationType();
			if (type.getName().startsWith("jakarta.ws.rs.") || type.isAnnotationPresent(HttpMethod.class)) {
				return true;
			}
		}
		return false;
	}

	public Class<?> type() {
		return type;
	}

	/** The path of a root resource class, {@code null} for a sub-resource class. */
	public PathPattern pattern() {
		return pattern;
	}

	/** Methods which are used for the path of the class itself. */
	public List<ResourceMethod> resourceMethods() {
		return resourceMethods;
	}

	/** Sub-resource methods and locators, most specific path first. */
	public List<ResourceMethod> subResourceMethods() {
		return subResourceMethods;
	}

	InstanceProvider instances() {
		return instances;
	}
}
