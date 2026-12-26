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

import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Function;

import org.eclipse.osgitech.sjrws.common.Injector;
import org.eclipse.osgitech.sjrws.common.Injector.Resolver;
import org.eclipse.osgitech.sjrws.common.Injector.Use;
import org.eclipse.osgitech.sjrws.common.Injector.Value;
import org.eclipse.osgitech.sjrws.common.Types;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.Encoded;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.MatrixParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.PathSegment;
import jakarta.ws.rs.ext.ParamConverter;
import jakarta.ws.rs.ext.ParamConverterProvider;

/** Creates the values for parameters and members with one of the {@code @...Param} annotations. */
final class Parameters {

	private static final Logger LOG = System.getLogger(Parameters.class.getName());

	private static final Map<Class<?>, Function<String, Object>> PRIMITIVES = Map.of(boolean.class, Boolean::valueOf,
			byte.class, Byte::valueOf, short.class, Short::valueOf, int.class, Integer::valueOf, long.class, Long::valueOf,
			float.class, Float::valueOf, double.class, Double::valueOf, char.class, Parameters::character);
	private static final Map<Class<?>, Class<?>> WRAPPERS = Map.of(Boolean.class, boolean.class, Byte.class, byte.class,
			Short.class, short.class, Integer.class, int.class, Long.class, long.class, Float.class, float.class,
			Double.class, double.class, Character.class, char.class);

	private final List<ParamConverterProvider> converters;
	private final Injector injector;

	Parameters(List<ParamConverterProvider> converters, Injector injector) {
		this.converters = converters;
		this.injector = injector;
	}

	private static Object character(String text) {
		if (text.length() != 1) {
			throw new IllegalArgumentException("Not a single character");
		}
		return text.charAt(0);
	}

	static ServerRequest request(Object context) {
		if (context instanceof ServerRequest request) {
			return request;
		}
		throw new IllegalStateException("Request parameters are not available outside of a request");
	}

	/** @param encoded whether the surrounding class or method is annotated with {@link Encoded} */
	Resolver resolver(boolean encoded) {
		return (element, type, genericType, annotations) -> resolve(element, type, genericType, annotations, encoded);
	}

	Value resolve(AnnotatedElement element, Class<?> type, Type genericType, Annotation[] annotations, boolean outerEncoded) {
		boolean raw = outerEncoded;
		String defaultValue = null;
		Annotation source = null;
		for (Annotation annotation : annotations) {
			switch (annotation) {
			case Encoded e -> raw = true;
			case DefaultValue d -> defaultValue = d.value();
			case PathParam p -> source = p;
			case QueryParam p -> source = p;
			case MatrixParam p -> source = p;
			case HeaderParam p -> source = p;
			case CookieParam p -> source = p;
			case FormParam p -> source = p;
			case BeanParam p -> source = p;
			default -> {
				// not relevant here
			}
			}
		}
		boolean decode = !raw;
		try {
			return resolve(type, genericType, annotations, outerEncoded, defaultValue, source, decode);
		} catch (NoConverterException e) {
			// A ParamConverterProvider can still come, so the application is set up, as the OSGi whiteboard
			// demands. The mistake is reported now and not only with the first request that hits it.
			String message = "The values of " + source + " cannot be converted to " + e.type.getName() + " for "
					+ describe(element) + ": the type has no ParamConverter, no public constructor with one String parameter "
					+ "and no static method valueOf(String) or fromString(String). Requests which need it are answered with "
					+ "status 500. Register a ParamConverterProvider for the type or use another type";
			LOG.log(Level.WARNING, message);
			return request -> {
				// no WebApplicationException, so that it is logged with an error id
				throw new IllegalStateException(message);
			};
		}
	}

	/** The type of a parameter for which there is no conversion from a string. */
	private static final class NoConverterException extends RuntimeException {

		private static final long serialVersionUID = 1L;
		private final transient Class<?> type;

		NoConverterException(Class<?> type) {
			super(null, null, false, false);
			this.type = type;
		}
	}

	private static String describe(AnnotatedElement element) {
		return switch (element) {
		case Parameter p -> "a parameter of " + p.getDeclaringExecutable();
		case Field f -> "the field " + f;
		case Method m -> "the method " + m;
		default -> element.toString();
		};
	}

	private Value resolve(Class<?> type, Type genericType, Annotation[] annotations, boolean outerEncoded, String defaultValue,
			Annotation source, boolean decode) {
		return switch (source) {
		case null -> null;
		case BeanParam p -> {
			Injector.Plan<?> plan = injector.plan(type, resolver(outerEncoded || type.isAnnotationPresent(Encoded.class)),
					Use.REQUEST);
			yield plan::create;
		}
		case PathParam p when type == PathSegment.class -> request -> {
			List<PathSegment> segments = request(request).uriInfo().segmentsOf(p.value(), decode);
			return segments.isEmpty() ? null : segments.get(segments.size() - 1);
		};
		case PathParam p when Collection.class.isAssignableFrom(type) && Types.argument(genericType) == PathSegment.class ->
			request -> request(request).uriInfo().segmentsOf(p.value(), decode);
		case PathParam p -> value(type, genericType, annotations, defaultValue, true,
				r -> r.uriInfo().pathParameterValues(p.value(), decode));
		case QueryParam p -> value(type, genericType, annotations, defaultValue, true,
				r -> r.uriInfo().getQueryParameters(decode).get(p.value()));
		case MatrixParam p -> value(type, genericType, annotations, defaultValue, true, r -> matrix(r, p.value(), decode));
		case HeaderParam p -> value(type, genericType, annotations, defaultValue, false, r -> r.getHeaders().get(p.value()));
		case CookieParam p when type == Cookie.class -> request -> request(request).getCookies().get(p.value());
		case CookieParam p -> value(type, genericType, annotations, defaultValue, false, r -> {
			Cookie cookie = r.getCookies().get(p.value());
			return cookie == null ? null : List.of(cookie.getValue());
		});
		case FormParam p -> form(p.value(), type, genericType, annotations, defaultValue, decode);
		default -> null;
		};
	}

	private static List<String> matrix(ServerRequest request, String name, boolean decode) {
		List<String> result = null;
		for (PathSegment segment : request.uriInfo().getPathSegments(decode)) {
			List<String> values = segment.getMatrixParameters().get(name);
			if (values != null) {
				if (result == null) {
					result = new ArrayList<>(values.size());
				}
				result.addAll(values);
			}
		}
		return result;
	}

	private Value form(String name, Class<?> type, Type genericType, Annotation[] annotations, String defaultValue,
			boolean decode) {
		Type elementType = type.isArray() ? type.getComponentType() : Types.argument(genericType);
		if (type == EntityPart.class) {
			return request -> request(request).form().part(name);
		}
		if (type == InputStream.class) {
			return request -> {
				EntityPart part = request(request).form().part(name);
				return part == null ? null : part.getContent();
			};
		}
		if (type == List.class && elementType == EntityPart.class) {
			return request -> request(request).form().parts(name);
		}
		return value(type, genericType, annotations, defaultValue, false, r -> r.form().values(name, decode));
	}

	private Value value(Class<?> type, Type genericType, Annotation[] annotations, String defaultValue, boolean inUri,
			Function<ServerRequest, List<String>> source) {
		Function<String, Object> whole = provided(type, genericType, annotations);
		if (whole == null) {
			Function<List<Object>, Object> collection = collection(type);
			if (collection != null) {
				Class<?> element = type.isArray() ? type.getComponentType() : Types.raw(Types.argument(genericType));
				Type elementType = type.isArray() ? element : Types.argument(genericType);
				Function<String, Object> converter = required(converter(element, elementType, annotations), element);
				return request -> {
					List<String> values = source.apply(request(request));
					if (values == null || values.isEmpty()) {
						values = defaultValue == null ? List.of() : List.of(defaultValue);
					}
					List<Object> converted = new ArrayList<>(values.size());
					for (String value : values) {
						converted.add(convert(converter, value, inUri));
					}
					return collection.apply(converted);
				};
			}
		}
		Function<String, Object> converter = whole == null ? required(converter(type, genericType, annotations), type) : whole;
		Object missing = type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0) : null;
		return request -> {
			List<String> values = source.apply(request(request));
			String value = values == null || values.isEmpty() ? defaultValue : values.get(0);
			return value == null ? missing : convert(converter, value, inUri);
		};
	}

	private static Function<String, Object> required(Function<String, Object> converter, Class<?> type) {
		if (converter == null) {
			throw new NoConverterException(type);
		}
		return converter;
	}

	/** Errors in the URI are answered with 404, all others with 400. The value itself is not disclosed. */
	private static Object convert(Function<String, Object> converter, String value, boolean inUri) {
		try {
			return converter.apply(value);
		} catch (WebApplicationException e) {
			throw e;
		} catch (RuntimeException e) {
			throw inUri ? new NotFoundException(e) : new BadRequestException(e);
		}
	}

	private static Function<List<Object>, Object> collection(Class<?> type) {
		if (type == List.class || type == Collection.class) {
			return list -> list;
		}
		if (type == Set.class) {
			return LinkedHashSet::new;
		}
		if (type == SortedSet.class) {
			return TreeSet::new;
		}
		if (type.isArray()) {
			return list -> {
				Object array = Array.newInstance(type.getComponentType(), list.size());
				for (int i = 0; i < list.size(); i++) {
					Array.set(array, i, list.get(i));
				}
				return array;
			};
		}
		return null;
	}

	/** Converter from a {@link ParamConverterProvider} of the application. */
	private Function<String, Object> provided(Class<?> type, Type genericType, Annotation[] annotations) {
		for (ParamConverterProvider provider : converters) {
			ParamConverter<?> converter = provider.getConverter(type, genericType, annotations);
			if (converter != null) {
				return converter::fromString;
			}
		}
		return null;
	}

	/** The conversions of chapter 3.2. {@code null} if there is none. */
	private Function<String, Object> converter(Class<?> type, Type genericType, Annotation[] annotations) {
		Function<String, Object> provided = provided(type, genericType, annotations);
		if (provided != null) {
			return provided;
		}
		if (type == String.class || type == Object.class || type == CharSequence.class) {
			return text -> text;
		}
		Function<String, Object> primitive = PRIMITIVES.get(WRAPPERS.getOrDefault(type, type));
		if (primitive != null) {
			return primitive;
		}
		if (!Modifier.isAbstract(type.getModifiers())) {
			try {
				Constructor<?> constructor = type.getConstructor(String.class);
				constructor.setAccessible(true);
				return text -> invoke(() -> constructor.newInstance(text));
			} catch (NoSuchMethodException e) {
				// try the factory methods
			}
		}
		// an enum often has its own fromString, while valueOf always exists
		String[] names = type.isEnum() ? new String[] { "fromString", "valueOf" } : new String[] { "valueOf", "fromString" };
		for (String name : names) {
			try {
				Method method = type.getMethod(name, String.class);
				if (Modifier.isStatic(method.getModifiers()) && type.isAssignableFrom(method.getReturnType())) {
					method.setAccessible(true);
					return text -> invoke(() -> method.invoke(null, text));
				}
			} catch (NoSuchMethodException e) {
				// try the next one
			}
		}
		return null;
	}

	private interface Invocation {
		Object call() throws ReflectiveOperationException;
	}

	private static Object invoke(Invocation invocation) {
		try {
			return invocation.call();
		} catch (InvocationTargetException e) {
			throw Injector.unchecked(e.getCause());
		} catch (ReflectiveOperationException e) {
			throw new ProcessingException(e);
		}
	}
}
