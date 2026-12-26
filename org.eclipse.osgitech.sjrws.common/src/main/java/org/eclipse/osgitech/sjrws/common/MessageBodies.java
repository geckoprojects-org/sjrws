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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.InterceptorContext;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.ReaderInterceptorContext;
import jakarta.ws.rs.ext.WriterInterceptor;
import jakarta.ws.rs.ext.WriterInterceptorContext;

/** Reads and writes entities through the interceptor chain. */
public final class MessageBodies {

	private MessageBodies() {
	}

	/** Thrown if there is no writer, so that the server can answer with an error. */
	public static final class NoWriterException extends ProcessingException {
		NoWriterException(Class<?> type, MediaType mediaType) {
			super("There is no message body writer for " + type.getName() + " and " + mediaType);
		}
	}

	public static Object read(ProviderRegistry providers, List<ReaderInterceptor> interceptors, Class<?> type,
			Type genericType, Annotation[] annotations, MediaType mediaType, MultivaluedMap<String, String> headers,
			InputStream entity, Map<String, Object> properties) throws IOException {
		return read(providers, interceptors, type, genericType, annotations, mediaType, headers, entity, properties, null);
	}

	/**
	 * @param atEnd takes what has to happen when the request is complete, so that a temporary file of the entity does not
	 *            stay for ever; {@code null} if nobody knows the end, the caller owns such a file then
	 */
	public static Object read(ProviderRegistry providers, List<ReaderInterceptor> interceptors, Class<?> type,
			Type genericType, Annotation[] annotations, MediaType mediaType, MultivaluedMap<String, String> headers,
			InputStream entity, Map<String, Object> properties, Consumer<Runnable> atEnd) throws IOException {
		return new Reader(providers, interceptors, type, genericType, annotations, mediaType, headers, entity, properties, atEnd)
				.proceed();
	}

	public static void write(ProviderRegistry providers, List<WriterInterceptor> interceptors, Object entity,
			Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out, Map<String, Object> properties) throws IOException {
		new Writer(providers, interceptors, entity, type, genericType, annotations, mediaType, headers, out, properties)
				.proceed();
	}

	private abstract static class Base implements InterceptorContext {

		final ProviderRegistry providers;
		private final Map<String, Object> properties;
		Class<?> type;
		Type genericType;
		Annotation[] annotations;
		MediaType mediaType;
		int next;

		Base(ProviderRegistry providers, Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType,
				Map<String, Object> properties) {
			this.providers = providers;
			this.type = type;
			this.genericType = genericType;
			this.annotations = annotations;
			this.mediaType = mediaType;
			this.properties = properties;
		}

		@Override
		public Object getProperty(String name) {
			return properties.get(name);
		}

		@Override
		public Collection<String> getPropertyNames() {
			return List.copyOf(properties.keySet());
		}

		@Override
		public void setProperty(String name, Object value) {
			if (value == null) {
				properties.remove(name);
			} else {
				properties.put(name, value);
			}
		}

		@Override
		public void removeProperty(String name) {
			properties.remove(name);
		}

		@Override
		public Annotation[] getAnnotations() {
			return annotations;
		}

		@Override
		public void setAnnotations(Annotation[] value) {
			if (value == null) {
				throw new NullPointerException("annotations");
			}
			annotations = value;
		}

		@Override
		public Class<?> getType() {
			return type;
		}

		@Override
		public void setType(Class<?> value) {
			type = value;
		}

		@Override
		public Type getGenericType() {
			return genericType;
		}

		@Override
		public void setGenericType(Type value) {
			genericType = value;
		}

		@Override
		public MediaType getMediaType() {
			return mediaType;
		}

		@Override
		public void setMediaType(MediaType value) {
			mediaType = value;
		}
	}

	private static final class Reader extends Base implements ReaderInterceptorContext {

		private final List<ReaderInterceptor> interceptors;
		private final MultivaluedMap<String, String> headers;
		private final Consumer<Runnable> atEnd;
		private InputStream in;

		Reader(ProviderRegistry providers, List<ReaderInterceptor> interceptors, Class<?> type, Type genericType,
				Annotation[] annotations, MediaType mediaType, MultivaluedMap<String, String> headers, InputStream in,
				Map<String, Object> properties, Consumer<Runnable> atEnd) {
			super(providers, type, genericType, annotations, mediaType, properties);
			this.atEnd = atEnd;
			this.interceptors = interceptors;
			this.headers = headers;
			this.in = in;
		}

		@Override
		@SuppressWarnings({ "unchecked", "rawtypes" })
		public Object proceed() throws IOException {
			if (next < interceptors.size()) {
				return interceptors.get(next++).aroundReadFrom(this);
			}
			MessageBodyReader reader = providers.getMessageBodyReader(type, genericType, annotations, mediaType);
			if (reader == null) {
				if (providers.config().getRuntimeType() == RuntimeType.SERVER) {
					throw new NotSupportedException();
				}
				throw new ProcessingException("There is no message body reader for " + type.getName() + " and " + mediaType);
			}
			Object result = reader.readFrom(type, genericType, annotations, mediaType, headers, in);
			// only the files of the own readers, a reader of the application decides itself about its files
			if (atEnd != null && (reader instanceof BasicProviders.FileContent || reader instanceof BasicProviders.PathContent)) {
				Path file = result instanceof File f ? f.toPath() : (Path) result;
				atEnd.accept(() -> BasicProviders.delete(file));
			}
			return result;
		}

		@Override
		public InputStream getInputStream() {
			return in;
		}

		@Override
		public void setInputStream(InputStream value) {
			in = value;
		}

		@Override
		public MultivaluedMap<String, String> getHeaders() {
			return headers;
		}
	}

	private static final class Writer extends Base implements WriterInterceptorContext {

		private final List<WriterInterceptor> interceptors;
		private final MultivaluedMap<String, Object> headers;
		private Object entity;
		private OutputStream out;

		Writer(ProviderRegistry providers, List<WriterInterceptor> interceptors, Object entity, Class<?> type,
				Type genericType, Annotation[] annotations, MediaType mediaType, MultivaluedMap<String, Object> headers,
				OutputStream out, Map<String, Object> properties) {
			super(providers, type, genericType, annotations, mediaType, properties);
			this.interceptors = interceptors;
			this.entity = entity;
			this.headers = headers;
			this.out = out;
		}

		@Override
		@SuppressWarnings({ "unchecked", "rawtypes" })
		public void proceed() throws IOException {
			if (next < interceptors.size()) {
				interceptors.get(next++).aroundWriteTo(this);
				return;
			}
			MessageBodyWriter writer = providers.getMessageBodyWriter(type, genericType, annotations, mediaType);
			if (writer == null) {
				throw new NoWriterException(type, mediaType);
			}
			writer.writeTo(entity, type, genericType, annotations, mediaType, headers, out);
		}

		@Override
		public void setMediaType(MediaType value) {
			super.setMediaType(value);
			headers.putSingle(HttpHeaders.CONTENT_TYPE, value);
		}

		@Override
		public Object getEntity() {
			return entity;
		}

		@Override
		public void setEntity(Object value) {
			if (value != null && !type.isInstance(value)) {
				type = value.getClass();
				genericType = type;
			}
			entity = value;
		}

		@Override
		public OutputStream getOutputStream() {
			return out;
		}

		@Override
		public void setOutputStream(OutputStream value) {
			out = value;
		}

		@Override
		public MultivaluedMap<String, Object> getHeaders() {
			return headers;
		}
	}
}
