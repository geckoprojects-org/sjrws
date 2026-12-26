/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.nano;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.Writer;
import java.lang.annotation.Annotation;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;
import com.grack.nanojson.JsonWriter;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NoContentException;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

/**
 * Reads and writes maps, lists, and the objects and arrays of nanojson, writes numbers and booleans. Other classes are left to
 * other providers, for example those of JSON-B or EMF.
 */
@Consumes({ MediaType.APPLICATION_JSON, "application/*+json" })
@Produces({ MediaType.APPLICATION_JSON, "application/*+json" })
final class NanoJsonProvider implements MessageBodyReader<Object>, MessageBodyWriter<Object> {

	private final RuntimeType runtime;

	NanoJsonProvider(RuntimeType runtime) {
		this.runtime = runtime;
	}

	/** Only a server can blame the sender with a status. */
	private RuntimeException invalid(String message, Throwable cause) {
		return runtime == RuntimeType.SERVER ? new BadRequestException(message, cause) : new ProcessingException(message, cause);
	}

	@Override
	public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return type == JsonObject.class || type == JsonArray.class
				|| (type == Map.class || type == List.class || type == Collection.class) && isReadable(type, generic);
	}

	@Override
	public boolean isWriteable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return type == JsonObject.class || type == JsonArray.class || type == Boolean.class || Number.class.isAssignableFrom(type)
				|| (Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type)) && isPlain(generic)
						&& !MultivaluedMap.class.isAssignableFrom(type);
	}

	/** Whether the elements can be JSON values, so that a list of some model class is not taken. */
	private static boolean isPlain(Type type) {
		if (!(type instanceof ParameterizedType parameterized)) {
			return true;
		}
		Type[] arguments = parameterized.getActualTypeArguments();
		Type element = arguments[arguments.length - 1];
		if (element instanceof ParameterizedType nested) {
			return nested.getRawType() instanceof Class<?> raw
					&& (Map.class.isAssignableFrom(raw) || Collection.class.isAssignableFrom(raw)) && isPlain(nested);
		}
		return !(element instanceof Class<?> c) || c == Object.class || c == String.class || c == Boolean.class
				|| Number.class.isAssignableFrom(c) || Map.class.isAssignableFrom(c) || Collection.class.isAssignableFrom(c);
	}

	/**
	 * Whether {@link #convert} can deliver exactly the declared type: an application must not find another class in a
	 * {@code List<Long>} than the one it declared.
	 */
	private static boolean isReadable(Class<?> raw, Type type) {
		if (!(type instanceof ParameterizedType parameterized)) {
			return true;
		}
		Type[] arguments = parameterized.getActualTypeArguments();
		if (raw == Map.class && arguments[0] != String.class && arguments[0] != Object.class) {
			return false;
		}
		Type element = arguments[arguments.length - 1];
		if (element instanceof ParameterizedType nested) {
			return (nested.getRawType() == Map.class || nested.getRawType() == List.class || nested.getRawType() == Collection.class)
					&& isReadable((Class<?>) nested.getRawType(), nested);
		}
		return !(element instanceof Class<?> c) || c == Object.class || c == String.class || c == Boolean.class || c == Map.class
				|| c == List.class || c == Collection.class || c == Number.class || c == Integer.class || c == Long.class
				|| c == Double.class || c == Float.class || c == Short.class || c == Byte.class || c == BigInteger.class
				|| c == BigDecimal.class;
	}

	/**
	 * Makes the elements what the type declares, in place. The parser chooses the class of a number by its value, so that
	 * without this a {@code List<Long>} would hold an {@code Integer} and fail in the application.
	 */
	@SuppressWarnings("unchecked")
	private Object convert(Object value, Type type) {
		Class<?> raw = type instanceof ParameterizedType parameterized ? (Class<?>) parameterized.getRawType()
				: type instanceof Class<?> c ? c : Object.class;
		if (value == null || raw == Object.class) {
			return value;
		}
		if (value instanceof Number number && Number.class.isAssignableFrom(raw)) {
			return number(number, raw);
		}
		if (!raw.isInstance(value)) {
			throw invalid("The JSON entity has not the expected structure", null);
		}
		if (type instanceof ParameterizedType parameterized) {
			Type[] arguments = parameterized.getActualTypeArguments();
			Type element = arguments[arguments.length - 1];
			if (value instanceof List<?> list) {
				((List<Object>) list).replaceAll(e -> convert(e, element));
			} else if (value instanceof Map<?, ?> map) {
				((Map<Object, Object>) map).replaceAll((k, v) -> convert(v, element));
			}
		}
		return value;
	}

	/** Converts without losing digits; a number that does not fit is the fault of the sender. */
	private Number number(Number number, Class<?> type) {
		try {
			if (type == Number.class) {
				return number;
			} else if (type == Double.class) {
				return number.doubleValue();
			} else if (type == Float.class) {
				return number.floatValue();
			}
			BigDecimal exact = number instanceof BigDecimal b ? b
					: number instanceof BigInteger b ? new BigDecimal(b)
							: number instanceof Double || number instanceof Float ? BigDecimal.valueOf(number.doubleValue())
									: BigDecimal.valueOf(number.longValue());
			if (type == BigDecimal.class) {
				return exact;
			} else if (exact.scale() > 0 && exact.stripTrailingZeros().scale() > 0
					|| (long) exact.precision() - exact.scale() > DepthLimit.MAX_NUMBER_LENGTH) {
				// the second condition keeps 1e999999999 from being written out as an integer
				throw new ArithmeticException("not an integer of the range");
			} else if (type == BigInteger.class) {
				return exact.toBigIntegerExact();
			} else if (type == Long.class) {
				return exact.longValueExact();
			} else if (type == Integer.class) {
				return exact.intValueExact();
			} else if (type == Short.class) {
				return exact.shortValueExact();
			}
			return exact.byteValueExact();
		} catch (ArithmeticException | NumberFormatException e) {
			// NumberFormatException: the parser made an infinite double of a huge exponent
			throw invalid("A number of the JSON entity does not fit the declared type", e);
		}
	}

	@Override
	public Object readFrom(Class<Object> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, String> headers, InputStream in) throws IOException {
		PushbackReader reader = new PushbackReader(
				new DepthLimit(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 1024), this::invalid));
		int first = reader.read();
		if (first < 0) {
			throw new NoContentException("The JSON entity is empty");
		}
		reader.unread(first);
		Object value;
		try {
			value = JsonParser.any().from((Reader) reader);
		} catch (JsonParserException e) {
			if (e.getCause() instanceof IOException io) {
				throw io;
			}
			throw invalid("The entity is not valid JSON", e);
		}
		if (!type.isInstance(value)) {
			throw invalid("The JSON entity has not the expected structure", null);
		}
		return convert(value, generic == null ? type : generic);
	}

	@Override
	public void writeTo(Object value, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
		Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
		JsonWriter.on(writer).value(value).done();
		writer.flush();
	}
}
