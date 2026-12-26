/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.b;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonReader;
import jakarta.json.JsonReaderFactory;
import jakarta.json.JsonValue;
import jakarta.json.JsonWriter;
import jakarta.json.JsonWriterFactory;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NoContentException;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

/** The objects, arrays and other values of JSON-P. */
@Consumes({ MediaType.APPLICATION_JSON, "application/*+json" })
@Produces({ MediaType.APPLICATION_JSON, "application/*+json" })
final class JsonValueProvider implements MessageBodyReader<JsonValue>, MessageBodyWriter<JsonValue> {

	/** The factories are expensive, because each one searches the implementation again. */
	private static final class Factories {
		static final JsonReaderFactory READER = Json.createReaderFactory(Map.of());
		static final JsonWriterFactory WRITER = Json.createWriterFactory(Map.of());
	}

	private final RuntimeType runtime;

	JsonValueProvider(RuntimeType runtime) {
		this.runtime = runtime;
	}

	@Override
	public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return JsonValue.class.isAssignableFrom(type);
	}

	@Override
	public boolean isWriteable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return JsonValue.class.isAssignableFrom(type);
	}

	@Override
	public JsonValue readFrom(Class<JsonValue> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, String> headers, InputStream in) throws IOException {
		PushbackInputStream content = new PushbackInputStream(in);
		int first = content.read();
		if (first < 0) {
			throw new NoContentException("The JSON entity is empty");
		}
		content.unread(first);
		JsonValue value;
		try (JsonReader reader = Factories.READER.createReader(content)) {
			value = reader.readValue();
		} catch (RuntimeException e) {
			// also other ones than JsonException, for example if it is nested too deeply
			if (e.getCause() instanceof IOException io) {
				throw io;
			}
			throw Failures.invalid(runtime, "The entity is not valid JSON", e);
		}
		if (!type.isInstance(value)) {
			throw Failures.invalid(runtime, "The JSON entity has not the expected structure", null);
		}
		return value;
	}

	@Override
	public void writeTo(JsonValue value, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
		try (JsonWriter writer = Factories.WRITER.createWriter(new Unclosed(out))) {
			writer.write(value);
		}
	}
}
