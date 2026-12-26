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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.GenericEntity;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.Providers;

final class EntityPartImpl implements EntityPart {

	private final String name;
	private final String fileName;
	private final MediaType mediaType;
	private final MultivaluedMap<String, String> headers;
	private final InputStream content;
	private final Object value;
	private final Type valueType;
	private boolean consumed;

	EntityPartImpl(String name, String fileName, MediaType mediaType, MultivaluedMap<String, String> headers,
			InputStream content) {
		this(name, fileName, mediaType, headers, content, null, null);
	}

	private EntityPartImpl(String name, String fileName, MediaType mediaType, MultivaluedMap<String, String> headers,
			InputStream content, Object value, Type valueType) {
		this.name = name;
		this.fileName = fileName;
		this.mediaType = mediaType;
		this.headers = headers;
		this.content = content;
		this.value = value;
		this.valueType = valueType;
	}

	/** The built-in providers, which are the same for every part, created when a part outside of a request needs them. */
	private static final class BuiltIn {
		static final ProviderRegistry PROVIDERS = new ProviderRegistry(new Config(RuntimeType.CLIENT), new Injector(type -> null));
	}

	/** Providers of the current request, or only the built-in ones outside of a request. */
	private static ProviderRegistry providers() {
		if (ContextLookup.CURRENT.isBound()
				&& ContextLookup.CURRENT.get().lookup(Providers.class) instanceof ProviderRegistry registry) {
			return registry;
		}
		return BuiltIn.PROVIDERS;
	}

	void writeContent(OutputStream out) throws IOException {
		if (value == null) {
			try (InputStream in = content) {
				in.transferTo(out);
			}
		} else {
			MessageBodies.write(providers(), List.of(), value, value.getClass(), valueType, ResponseImpl.NO_ANNOTATIONS,
					mediaType, new Headers<>(), out, new HashMap<>());
		}
	}

	@Override
	public String getName() {
		return name;
	}

	@Override
	public Optional<String> getFileName() {
		return Optional.ofNullable(fileName);
	}

	@Override
	public InputStream getContent() {
		if (value == null) {
			return content;
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			writeContent(out);
		} catch (IOException e) {
			throw new IllegalStateException("Cannot convert the content of the part", e);
		}
		return new ByteArrayInputStream(out.toByteArray());
	}

	@Override
	public <T> T getContent(Class<T> type) throws IOException {
		return convert(type, type);
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T getContent(GenericType<T> type) throws IOException {
		return (T) convert(type.getRawType(), type.getType());
	}

	@SuppressWarnings("unchecked")
	private <T> T convert(Class<T> type, Type genericType) throws IOException {
		if (consumed) {
			throw new IllegalStateException("The content of the part was already consumed");
		}
		consumed = true;
		if (value != null && type.isInstance(value)) {
			return (T) value;
		}
		ProviderRegistry providers = providers();
		if (providers.getMessageBodyReader(type, genericType, ResponseImpl.NO_ANNOTATIONS, mediaType) == null) {
			throw new IllegalArgumentException("There is no message body reader for " + type.getName());
		}
		return (T) MessageBodies.read(providers, List.of(), type, genericType, ResponseImpl.NO_ANNOTATIONS, mediaType,
				headers, getContent(), new HashMap<>());
	}

	@Override
	public MultivaluedMap<String, String> getHeaders() {
		return headers;
	}

	@Override
	public MediaType getMediaType() {
		return mediaType;
	}

	static final class Builder implements EntityPart.Builder {

		private final String name;
		private String fileName;
		private MediaType mediaType;
		private final Headers<String> headers = new Headers<>();
		private InputStream content;
		private Object value;
		private Type valueType;

		Builder(String name) {
			this.name = notNull(name);
		}

		private static <T> T notNull(T value) {
			if (value == null) {
				throw new IllegalArgumentException("Argument must not be null");
			}
			return value;
		}

		@Override
		public EntityPart.Builder mediaType(MediaType type) {
			mediaType = notNull(type);
			return this;
		}

		@Override
		public EntityPart.Builder mediaType(String type) {
			mediaType = MediaTypes.parse(type);
			return this;
		}

		@Override
		public EntityPart.Builder header(String header, String... values) {
			headers.addAll(notNull(header), notNull(values));
			return this;
		}

		@Override
		public EntityPart.Builder headers(MultivaluedMap<String, String> values) {
			notNull(values).forEach((header, list) -> headers.addAll(header, list));
			return this;
		}

		@Override
		public EntityPart.Builder fileName(String file) {
			// null is tolerated, because parts without a file name are often copied this way
			fileName = file;
			return this;
		}

		@Override
		public EntityPart.Builder content(InputStream stream) {
			content = notNull(stream);
			value = null;
			return this;
		}

		@Override
		public <T> EntityPart.Builder content(T object, Class<? extends T> type) {
			return value(object, notNull(type));
		}

		@Override
		public <T> EntityPart.Builder content(T object, GenericType<T> type) {
			return value(object, notNull(type).getType());
		}

		private EntityPart.Builder value(Object object, Type type) {
			notNull(object);
			if (object instanceof InputStream stream) {
				return content(stream);
			}
			value = object instanceof GenericEntity<?> generic ? generic.getEntity() : object;
			valueType = object instanceof GenericEntity<?> generic ? generic.getType() : type;
			content = null;
			return this;
		}

		@Override
		public EntityPart build() {
			if (content == null && value == null) {
				throw new IllegalStateException("The part has no content");
			}
			MediaType type = Objects.requireNonNullElseGet(mediaType,
					() -> headers.getFirst(HttpHeaders.CONTENT_TYPE) != null
							? MediaTypes.parse(headers.getFirst(HttpHeaders.CONTENT_TYPE))
							: content != null && fileName != null ? MediaType.APPLICATION_OCTET_STREAM_TYPE
									: MediaType.TEXT_PLAIN_TYPE);
			headers.putSingle(HttpHeaders.CONTENT_TYPE, MediaTypes.toString(type));
			return new EntityPartImpl(name, fileName, type, headers, content, value, valueType);
		}
	}
}
