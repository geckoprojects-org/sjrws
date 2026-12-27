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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.io.Reader;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.nio.file.Path;

import jakarta.json.JsonValue;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NoContentException;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.Providers;

/** Any object with JSON-B. Applications can provide their own {@link Jsonb} with a {@link ContextResolver}. */
@Consumes({ MediaType.APPLICATION_JSON, "application/*+json" })
@Produces({ MediaType.APPLICATION_JSON, "application/*+json" })
final class JsonBindingProvider implements MessageBodyReader<Object>, MessageBodyWriter<Object> {

	private final RuntimeType runtime;
	private final Implementations implementations;

	@Context
	private Providers providers;

	JsonBindingProvider(RuntimeType runtime, Implementations implementations) {
		this.runtime = runtime;
		this.implementations = implementations;
	}

	private static boolean isObject(Class<?> type) {
		return type != byte[].class && type != String.class && !JsonValue.class.isAssignableFrom(type)
				&& !InputStream.class.isAssignableFrom(type) && !Reader.class.isAssignableFrom(type)
				&& !File.class.isAssignableFrom(type) && !Path.class.isAssignableFrom(type)
				&& !StreamingOutput.class.isAssignableFrom(type) && !Form.class.isAssignableFrom(type)
				&& !type.getName().startsWith("jakarta.activation.") && !type.getName().startsWith("javax.xml.");
	}

	@Override
	public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return isObject(type);
	}

	@Override
	public boolean isWriteable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return isObject(type);
	}

	private Jsonb jsonb(Class<?> type, MediaType mediaType) {
		ContextResolver<Jsonb> resolver = providers.getContextResolver(Jsonb.class, mediaType);
		Jsonb jsonb = resolver == null ? null : resolver.getContext(type);
		return jsonb == null ? implementations.jsonb() : jsonb;
	}

	@Override
	public Object readFrom(Class<Object> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, String> headers, InputStream in) throws IOException {
		PushbackInputStream content = new PushbackInputStream(in);
		int first = content.read();
		if (first < 0) {
			throw new NoContentException("The JSON entity is empty");
		}
		content.unread(first);
		// not inside the try: a missing implementation is not the fault of the sender
		Jsonb jsonb = jsonb(type, mediaType);
		try {
			return jsonb.fromJson(content, generic);
		} catch (RuntimeException e) {
			// also other ones than JsonbException, for example if it is nested too deeply
			IOException io = Failures.io(e);
			if (io != null) {
				throw io;
			}
			throw Failures.invalid(runtime, "The entity is not valid JSON or does not match the expected type", e);
		}
	}

	@Override
	public void writeTo(Object value, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
		try {
			jsonb(type, mediaType).toJson(value, generic, new Unclosed(out));
		} catch (JsonbException e) {
			throw new IOException("The entity cannot be written as JSON", e);
		}
	}
}
