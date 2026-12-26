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
		return type == JsonObject.class || type == JsonArray.class || type == Map.class && isPlain(generic)
				|| (type == List.class || type == Collection.class) && isPlain(generic);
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
		return value;
	}

	@Override
	public void writeTo(Object value, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
		Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
		JsonWriter.on(writer).value(value).done();
		writer.flush();
	}
}
