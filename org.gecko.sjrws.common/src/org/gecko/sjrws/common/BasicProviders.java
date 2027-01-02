/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.common;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NoContentException;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

/** The entity providers every implementation has to include. */
final class BasicProviders {

	/** Stateless, so one instance for the whole JVM is enough. */
	private static final List<Object> ALL = create();

	private BasicProviders() {
	}

	static List<Object> all() {
		return ALL;
	}

	private static List<Object> create() {
		List<Object> providers = new ArrayList<>(List.of(new Bytes(), new Text(), new Streams(), new Readers(), new FileContent(),
				new PathContent(), new Streaming(), new Scalars(), new Forms(), new FormObjects(), new Multipart()));
		addOptional(providers, "XmlSourceProvider");
		addOptional(providers, "DataSourceProvider");
		return List.copyOf(providers);
	}

	/** The java.xml module and the activation API are not present in every runtime. */
	private static void addOptional(List<Object> providers, String name) {
		try {
			providers.add(Class.forName(BasicProviders.class.getPackageName() + '.' + name, true,
					BasicProviders.class.getClassLoader()).getDeclaredConstructor().newInstance());
		} catch (ReflectiveOperationException | LinkageError e) {
			// its API is not available, so no application class can use it
		}
	}

	/**
	 * The charset to write with. The name can come from the Accept header of a request, so one which Java does not know
	 * is no error: UTF-8 is written, and the Content-Type says so instead of announcing what the entity is not.
	 */
	static Charset charset(MediaType type, MultivaluedMap<String, Object> headers) {
		String name = type == null ? null : type.getParameters().get(MediaType.CHARSET_PARAMETER);
		try {
			return name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
		} catch (IllegalArgumentException e) {
			headers.putSingle(HttpHeaders.CONTENT_TYPE, type.withCharset(StandardCharsets.UTF_8.name()));
			return StandardCharsets.UTF_8;
		}
	}

	static Charset requestCharset(MediaType type) {
		String name = type == null ? null : type.getParameters().get(MediaType.CHARSET_PARAMETER);
		try {
			return name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("Unsupported charset", e);
		}
	}

	abstract static class Writes<T> implements MessageBodyWriter<T> {

		private final Class<T> type;

		Writes(Class<T> type) {
			this.type = type;
		}

		@Override
		public boolean isWriteable(Class<?> t, Type generic, Annotation[] annotations, MediaType mediaType) {
			return type.isAssignableFrom(t);
		}

		@Override
		public void writeTo(T value, Class<?> t, Type generic, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
			write(value, mediaType, headers, out);
		}

		abstract void write(T value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException;
	}

	abstract static class Both<T> extends Writes<T> implements MessageBodyReader<T> {

		private final Class<T> type;

		Both(Class<T> type) {
			super(type);
			this.type = type;
		}

		@Override
		public boolean isReadable(Class<?> t, Type generic, Annotation[] annotations, MediaType mediaType) {
			return t == type;
		}

		@Override
		public T readFrom(Class<T> t, Type generic, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, String> headers, InputStream in) throws IOException {
			return read(mediaType, in);
		}

		abstract T read(MediaType mediaType, InputStream in) throws IOException;
	}

	@Produces({ MediaType.APPLICATION_OCTET_STREAM, MediaType.WILDCARD })
	static final class Bytes extends Both<byte[]> {
		Bytes() {
			super(byte[].class);
		}

		@Override
		void write(byte[] value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			out.write(value);
		}

		@Override
		byte[] read(MediaType mediaType, InputStream in) throws IOException {
			return in.readAllBytes();
		}
	}

	@Produces({ MediaType.TEXT_PLAIN, MediaType.WILDCARD })
	static final class Text extends Both<String> {
		Text() {
			super(String.class);
		}

		@Override
		void write(String value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			out.write(value.getBytes(charset(mediaType, headers)));
		}

		@Override
		String read(MediaType mediaType, InputStream in) throws IOException {
			return new String(in.readAllBytes(), requestCharset(mediaType));
		}
	}

	@Produces({ MediaType.APPLICATION_OCTET_STREAM, MediaType.WILDCARD })
	static final class Streams extends Both<InputStream> {
		Streams() {
			super(InputStream.class);
		}

		@Override
		void write(InputStream value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			try (value) {
				value.transferTo(out);
			}
		}

		@Override
		InputStream read(MediaType mediaType, InputStream in) {
			return in;
		}
	}

	@Produces({ MediaType.TEXT_PLAIN, MediaType.WILDCARD })
	static final class Readers extends Both<Reader> {
		Readers() {
			super(Reader.class);
		}

		@Override
		void write(Reader value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			try (value) {
				Writer writer = new OutputStreamWriter(out, charset(mediaType, headers));
				value.transferTo(writer);
				writer.flush();
			}
		}

		@Override
		Reader read(MediaType mediaType, InputStream in) {
			return new BufferedReader(new InputStreamReader(in, requestCharset(mediaType)));
		}
	}

	@Produces({ MediaType.APPLICATION_OCTET_STREAM, MediaType.WILDCARD })
	static final class FileContent extends Both<File> {
		FileContent() {
			super(File.class);
		}

		@Override
		void write(File value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			Files.copy(value.toPath(), out);
		}

		@Override
		File read(MediaType mediaType, InputStream in) throws IOException {
			return store(in).toFile();
		}
	}

	/** Required by Jakarta REST 5. */
	@Produces({ MediaType.APPLICATION_OCTET_STREAM, MediaType.WILDCARD })
	static final class PathContent extends Both<Path> {
		PathContent() {
			super(Path.class);
		}

		@Override
		void write(Path value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			Files.copy(value, out);
		}

		@Override
		Path read(MediaType mediaType, InputStream in) throws IOException {
			return store(in);
		}
	}

	/**
	 * The entity as a temporary file. On a server it is deleted when the request is complete, see
	 * {@link MessageBodies#read}. Elsewhere it belongs to the application, which has to delete or move it.
	 */
	private static Path store(InputStream in) throws IOException {
		// createTempFile restricts access to the owner of the process (CWE-377)
		Path file = Files.createTempFile("sjrws", ".tmp");
		boolean success = false;
		try {
			// not Files.copy, which would replace the file by one that others can read
			try (OutputStream out = Files.newOutputStream(file)) {
				in.transferTo(out);
			}
			success = true;
		} finally {
			if (!success) {
				Files.deleteIfExists(file);
			}
		}
		return file;
	}

	/** Deletes a file of {@link #store}. The application can have moved or deleted it before. */
	static void delete(Path file) {
		try {
			Files.deleteIfExists(file);
		} catch (IOException e) {
			throw new UncheckedIOException("The temporary file of a request entity could not be deleted. It stays in the"
					+ " directory of the system property java.io.tmpdir and uses space there until somebody removes it."
					+ " Check the permissions of that directory.", e);
		}
	}

	@Produces({ MediaType.APPLICATION_OCTET_STREAM, MediaType.WILDCARD })
	static final class Streaming extends Writes<StreamingOutput> {
		Streaming() {
			super(StreamingOutput.class);
		}

		@Override
		void write(StreamingOutput value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			value.write(out);
		}
	}

	/** Boolean, Character and Number, only for text/plain. */
	@Consumes(MediaType.TEXT_PLAIN)
	@Produces(MediaType.TEXT_PLAIN)
	static final class Scalars implements MessageBodyReader<Object>, MessageBodyWriter<Object> {

		private static boolean supported(Class<?> type) {
			return type.isPrimitive() && type != void.class || type == Boolean.class || type == Character.class
					|| Number.class.isAssignableFrom(type);
		}

		@Override
		public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
			return supported(type);
		}

		@Override
		public boolean isWriteable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
			return supported(type) && MediaType.TEXT_PLAIN_TYPE.isCompatible(mediaType);
		}

		@Override
		public Object readFrom(Class<Object> type, Type generic, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, String> headers, InputStream in) throws IOException {
			String text = new String(in.readAllBytes(), requestCharset(mediaType));
			if (text.isEmpty()) {
				throw new NoContentException("The entity is empty");
			}
			try {
				return parse(text, type);
			} catch (IllegalArgumentException e) {
				throw new BadRequestException("The entity is not a valid " + type.getSimpleName(), e);
			}
		}

		@Override
		public void writeTo(Object value, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
			out.write(value.toString().getBytes(charset(mediaType, headers)));
		}
	}

	/** Converts text to a primitive type, its wrapper or a number. */
	static Object parse(String text, Class<?> type) {
		if (type == boolean.class || type == Boolean.class) {
			// Boolean.valueOf takes everything else for false, also "yes" and "1"
			if (!text.equalsIgnoreCase("true") && !text.equalsIgnoreCase("false")) {
				throw new IllegalArgumentException("Neither true nor false");
			}
			return Boolean.valueOf(text);
		} else if (type == char.class || type == Character.class) {
			if (text.length() != 1) {
				throw new IllegalArgumentException("Not a single character");
			}
			return text.charAt(0);
		} else if (type == int.class || type == Integer.class) {
			return Integer.valueOf(text);
		} else if (type == long.class || type == Long.class) {
			return Long.valueOf(text);
		} else if (type == double.class || type == Double.class) {
			return Double.valueOf(text);
		} else if (type == float.class || type == Float.class) {
			return Float.valueOf(text);
		} else if (type == short.class || type == Short.class) {
			return Short.valueOf(text);
		} else if (type == byte.class || type == Byte.class) {
			return Byte.valueOf(text);
		}
		if (type == BigDecimal.class || type == Number.class || type == BigInteger.class) {
			// the cost of BigInteger parsing and of expanding an exponent is not linear
			if (text.length() > 1000) {
				throw new IllegalArgumentException("The number is too long");
			}
			return type == BigInteger.class ? new BigInteger(text) : new BigDecimal(text);
		} else if (type == AtomicInteger.class) {
			return new AtomicInteger(Integer.parseInt(text));
		} else if (type == AtomicLong.class) {
			return new AtomicLong(Long.parseLong(text));
		}
		try {
			return type.getConstructor(String.class).newInstance(text);
		} catch (InvocationTargetException e) {
			throw new IllegalArgumentException(e.getCause());
		} catch (ReflectiveOperationException e) {
			throw new IllegalArgumentException("Unsupported number type " + type.getName(), e);
		}
	}

	static void writeForm(MultivaluedMap<?, ?> form, MediaType mediaType, MultivaluedMap<String, Object> headers,
			OutputStream out) throws IOException {
		Charset charset = charset(mediaType, headers);
		StringBuilder sb = new StringBuilder();
		form.forEach((name, values) -> {
			for (Object value : (Collection<?>) values) {
				if (!sb.isEmpty()) {
					sb.append('&');
				}
				sb.append(URLEncoder.encode(name.toString(), charset));
				if (value != null) {
					sb.append('=').append(URLEncoder.encode(value.toString(), charset));
				}
			}
		});
		out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
	}

	static MultivaluedMap<String, String> readForm(InputStream in, boolean decode) throws IOException {
		try {
			return UriUtil.parseForm(new String(in.readAllBytes(), StandardCharsets.UTF_8), decode);
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("The form is not valid: " + e.getMessage(), e);
		}
	}

	@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
	@Produces(MediaType.APPLICATION_FORM_URLENCODED)
	@SuppressWarnings("rawtypes")
	static final class Forms extends Both<MultivaluedMap> {
		Forms() {
			super(MultivaluedMap.class);
		}

		@Override
		void write(MultivaluedMap value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			writeForm(value, mediaType, headers, out);
		}

		@Override
		MultivaluedMap read(MediaType mediaType, InputStream in) throws IOException {
			return readForm(in, true);
		}
	}

	@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
	@Produces(MediaType.APPLICATION_FORM_URLENCODED)
	static final class FormObjects extends Both<Form> {
		FormObjects() {
			super(Form.class);
		}

		@Override
		void write(Form value, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
				throws IOException {
			writeForm(value.asMap(), mediaType, headers, out);
		}

		@Override
		Form read(MediaType mediaType, InputStream in) throws IOException {
			return new Form(readForm(in, true));
		}
	}

	@Consumes(MediaType.MULTIPART_FORM_DATA)
	@Produces(MediaType.MULTIPART_FORM_DATA)
	static final class Multipart implements MessageBodyReader<List<EntityPart>>, MessageBodyWriter<List<EntityPart>> {

		private static boolean supported(Class<?> type, Type generic) {
			return List.class.isAssignableFrom(type) && EntityPart.class.isAssignableFrom(Types.raw(Types.argument(generic)));
		}

		@Override
		public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
			return type == List.class && supported(type, generic);
		}

		@Override
		public boolean isWriteable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
			return supported(type, generic);
		}

		@Override
		public List<EntityPart> readFrom(Class<List<EntityPart>> type, Type generic, Annotation[] annotations,
				MediaType mediaType, MultivaluedMap<String, String> headers, InputStream in) throws IOException {
			return MultipartFormat.read(in, mediaType);
		}

		@Override
		public void writeTo(List<EntityPart> parts, Class<?> type, Type generic, Annotation[] annotations,
				MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
			MultipartFormat.write(parts, mediaType, headers, out);
		}
	}

	static InputStream empty() {
		return new ByteArrayInputStream(new byte[0]);
	}
}
