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
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.Reader;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.ResponseProcessingException;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.GenericEntity;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;

/** Response, either built by an application or received by the client. */
public final class ResponseImpl extends Response {

	public static final Annotation[] NO_ANNOTATIONS = {};

	/** Converts the entity stream of a received response. */
	@FunctionalInterface
	public interface EntityReader {
		Object read(Class<?> type, Type genericType, Annotation[] annotations, InputStream entity) throws IOException;
	}

	private StatusType status;
	private final MultivaluedMap<String, Object> headers;
	private Object entity;
	private Type entityType;
	private Annotation[] annotations;
	private InputStream stream;
	private EntityReader reader;
	private byte[] buffer;
	/** Bytes, the largest entity which is collected in memory. */
	private long maxBuffered = Long.MAX_VALUE;
	private boolean consumed;
	private boolean closed;

	ResponseImpl(StatusType status, MultivaluedMap<String, Object> headers, Object entity, Annotation[] annotations) {
		this.status = status;
		this.headers = headers;
		this.annotations = annotations == null ? NO_ANNOTATIONS : annotations;
		setEntity(entity);
	}

	/** A received response. */
	public ResponseImpl(StatusType status, MultivaluedMap<String, Object> headers, InputStream stream, EntityReader reader) {
		this(status, headers, null, NO_ANNOTATIONS);
		this.stream = stream;
		this.reader = reader;
	}

	/**
	 * A received response from a server which is not trusted.
	 *
	 * @param maxBuffered bytes, the largest entity which is collected in memory: by {@link #bufferEntity()}, and for
	 *                    every type which is not a stream that the application reads itself (CWE-770)
	 */
	public ResponseImpl(StatusType status, MultivaluedMap<String, Object> headers, InputStream stream, EntityReader reader,
			long maxBuffered) {
		this(status, headers, stream, reader);
		this.maxBuffered = maxBuffered;
	}

	/** Fails as soon as more is read than the client may collect. */
	private final class Limited extends FilterInputStream {

		/**
		 * Bytes. Up to this an entity is read into an array of its announced length. The array is there before
		 * the bytes are, so a server which only announces them must not get much memory for it (CWE-770).
		 */
		private static final int DIRECT = 256 * 1024;

		private long rest = maxBuffered;
		/** Negative if the server did not say it. */
		private long length = -1;

		Limited(InputStream in) {
			super(in);
			// an announced length that is too large is refused before anything of it is read
			String announced = getHeaderString(HttpHeaders.CONTENT_LENGTH);
			try {
				if (announced != null) {
					length = Long.parseLong(announced.trim());
					if (length > maxBuffered) {
						rest = -1;
					}
				}
			} catch (NumberFormatException e) {
				// then the bytes are counted
			}
		}

		/**
		 * The usual way to read an entity. The method of the JDK collects pieces of 16 KB and copies them
		 * into the result, which is twice the memory, and it takes 16 KB for the smallest entity. The
		 * announced length tells how much is needed.
		 */
		@Override
		public byte[] readAllBytes() throws IOException {
			if (length < 0 || length > DIRECT) {
				return super.readAllBytes();
			}
			byte[] announced = new byte[(int) length];
			int n = readNBytes(announced, 0, announced.length);
			if (n < announced.length) {
				return Arrays.copyOf(announced, n);
			}
			int next = read();
			if (next < 0) {
				return announced;
			}
			// more than announced, which no transport delivers
			ByteArrayOutputStream all = new ByteArrayOutputStream();
			all.write(announced);
			all.write(next);
			all.write(super.readAllBytes());
			return all.toByteArray();
		}

		private void check() throws IOException {
			if (rest < 0) {
				throw tooLarge();
			}
		}

		private int count(int n) throws IOException {
			if (n > 0 && (rest -= n) < 0) {
				throw tooLarge();
			}
			return n;
		}

		@Override
		public int read() throws IOException {
			check();
			int b = in.read();
			count(b < 0 ? 0 : 1);
			return b;
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			check();
			// one byte more than allowed shows that there is more
			return count(in.read(bytes, offset, (int) Math.min(length, Math.max(rest, 0) + 1)));
		}

		@Override
		public long skip(long n) throws IOException {
			check();
			long skipped = in.skip(Math.min(n, Math.max(rest, 0) + 1));
			if ((rest -= skipped) < 0) {
				throw tooLarge();
			}
			return skipped;
		}

		@Override
		public boolean markSupported() {
			return false;
		}
	}

	private IOException tooLarge() {
		return new IOException("The entity of the response is larger than " + maxBuffered + " bytes, the most that is "
				+ "collected in memory. Nothing of it is returned and the connection is closed. Read the entity as an "
				+ "InputStream, or raise sjrws.client.max.entity.size");
	}

	/** The response itself, or a copy of one which was not created by this implementation. */
	public static ResponseImpl of(Response response) {
		if (response instanceof ResponseImpl impl) {
			return impl;
		}
		Headers<Object> headers = new Headers<>();
		headers.putAll(response.getMetadata());
		return new ResponseImpl(response.getStatusInfo(), headers, response.getEntity(), null);
	}

	/**
	 * A response with the content of the given one, which can be changed without changing that: an application
	 * may return the same object for many requests, also at the same time.
	 */
	public static ResponseImpl detached(Response response) {
		Headers<Object> headers = new Headers<>();
		response.getMetadata().forEach((name, values) -> headers.put(name, new ArrayList<>(values)));
		if (!(response instanceof ResponseImpl impl)) {
			return new ResponseImpl(response.getStatusInfo(), headers, response.getEntity(), null);
		}
		ResponseImpl result = new ResponseImpl(impl.status, headers, null, impl.annotations);
		result.entity = impl.entity;
		result.entityType = impl.entityType;
		result.stream = impl.stream;
		result.reader = impl.reader;
		result.buffer = impl.buffer;
		result.maxBuffered = impl.maxBuffered;
		result.consumed = impl.consumed;
		result.closed = impl.closed;
		return result;
	}

	public void setStatus(StatusType status) {
		this.status = status;
	}

	public void setEntity(Object value) {
		if (value instanceof GenericEntity<?> generic) {
			entity = generic.getEntity();
			entityType = generic.getType();
		} else {
			entity = value;
			entityType = value == null ? null : value.getClass();
		}
	}

	public void setEntity(Object value, Annotation[] newAnnotations) {
		setEntity(value);
		annotations = newAnnotations == null ? NO_ANNOTATIONS : newAnnotations;
	}

	/** Adds the annotations of the resource method to those which were given with the entity. */
	public void addAnnotations(Annotation[] additional) {
		if (annotations.length == 0) {
			annotations = additional;
		} else if (annotations != additional) {
			annotations = Stream.concat(Stream.of(annotations), Stream.of(additional)).distinct().toArray(Annotation[]::new);
		}
	}

	/** Type given with a {@link GenericEntity}, otherwise the class of the entity. */
	public Type getEntityType() {
		return entityType;
	}

	public Annotation[] getEntityAnnotations() {
		return annotations;
	}

	@Override
	public int getStatus() {
		return status.getStatusCode();
	}

	@Override
	public StatusType getStatusInfo() {
		return status;
	}

	@Override
	public Object getEntity() {
		open();
		if (entity == null && stream != null) {
			if (consumed && buffer == null) {
				throw new IllegalStateException("The entity was already consumed");
			}
			return buffer == null ? hasEntity() ? stream : null : new ByteArrayInputStream(buffer);
		}
		return entity;
	}

	@Override
	public <T> T readEntity(Class<T> type) {
		return readEntity(type, NO_ANNOTATIONS);
	}

	@Override
	public <T> T readEntity(GenericType<T> type) {
		return readEntity(type, NO_ANNOTATIONS);
	}

	@Override
	public <T> T readEntity(Class<T> type, Annotation[] readAnnotations) {
		return read(type, type, readAnnotations);
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T readEntity(GenericType<T> type, Annotation[] readAnnotations) {
		return (T) read(type.getRawType(), type.getType(), readAnnotations);
	}

	@SuppressWarnings("unchecked")
	private <T> T read(Class<T> type, Type genericType, Annotation[] readAnnotations) {
		open();
		if (stream == null) {
			if (entity != null && type.isInstance(entity)) {
				return (T) entity;
			}
			throw entity == null ? new IllegalStateException("The response has no entity")
					: new ProcessingException("The entity cannot be converted, the response was not received from a server");
		}
		if (consumed && buffer == null) {
			throw new IllegalStateException("The entity was already consumed");
		}
		consumed = true;
		boolean streaming = InputStream.class.isAssignableFrom(type) || Reader.class.isAssignableFrom(type)
				|| AutoCloseable.class.isAssignableFrom(type);
		InputStream in = buffer != null ? new ByteArrayInputStream(buffer)
				: streaming || maxBuffered == Long.MAX_VALUE ? stream : new Limited(stream);
		boolean success = false;
		try {
			T result = (T) reader.read(type, genericType, readAnnotations == null ? NO_ANNOTATIONS : readAnnotations, in);
			success = true;
			return result;
		} catch (IOException e) {
			throw new ResponseProcessingException(this, e);
		} finally {
			if (buffer == null && (!streaming || !success)) {
				closeStream();
			}
		}
	}

	/** The stream of a received response. */
	public InputStream getEntityStream() {
		return buffer == null ? stream : new ByteArrayInputStream(buffer);
	}

	public void setEntityStream(InputStream newStream) {
		stream = newStream;
		buffer = null;
	}

	@Override
	public boolean hasEntity() {
		open();
		if (entity != null || buffer != null && buffer.length > 0) {
			return true;
		}
		if (stream == null || buffer != null) {
			return false;
		}
		if (consumed) {
			return true;
		}
		try {
			PushbackInputStream peek = stream instanceof PushbackInputStream p ? p : new PushbackInputStream(stream, 1);
			stream = peek;
			int b = peek.read();
			if (b < 0) {
				return false;
			}
			peek.unread(b);
			return true;
		} catch (IOException e) {
			throw new ProcessingException(e);
		}
	}

	@Override
	public boolean bufferEntity() {
		open();
		if (stream == null || consumed && buffer == null) {
			return false;
		}
		if (buffer == null) {
			try {
				buffer = (maxBuffered == Long.MAX_VALUE ? stream : new Limited(stream)).readAllBytes();
			} catch (IOException e) {
				consumed = true;
				throw new ProcessingException(e);
			} finally {
				closeStream();
			}
		}
		return true;
	}

	/**
	 * Keeps the beginning of the entity and closes the stream, for a response whose entity nobody asked for.
	 * Unlike {@link #bufferEntity()} it never fails: what does not come in time or is too much is left out.
	 *
	 * @param max     bytes to keep at most
	 * @param timeout how long to read at most, zero for no limit. A single read which blocks is not ended by this
	 */
	public void bufferPrefix(int max, Duration timeout) {
		if (closed || stream == null || buffer != null || consumed) {
			return;
		}
		ByteArrayOutputStream kept = new ByteArrayOutputStream();
		long start = System.nanoTime();
		try {
			// one byte more, so that the end of an entity which fits is seen and the connection can be used again
			byte[] block = new byte[Math.min(max + 1, 8 * 1024)];
			while (kept.size() <= max && (timeout.isZero() || System.nanoTime() - start < timeout.toNanos())) {
				int n = stream.read(block, 0, Math.min(block.length, max + 1 - kept.size()));
				if (n < 0) {
					break;
				}
				kept.write(block, 0, n);
			}
		} catch (IOException e) {
			// the part is all there is
		} finally {
			closeStream();
		}
		buffer = kept.size() > max ? Arrays.copyOf(kept.toByteArray(), max) : kept.toByteArray();
	}

	private void open() {
		if (closed) {
			throw new IllegalStateException("The response is closed");
		}
	}

	@Override
	public void close() {
		if (!closed) {
			closed = true;
			buffer = null;
			if (stream != null) {
				try {
					stream.close();
				} catch (IOException e) {
					throw new ProcessingException(e);
				}
			}
		}
	}

	private void closeStream() {
		if (stream != null) {
			try {
				stream.close();
			} catch (IOException e) {
				// the entity is already read or no longer of interest
			}
		}
	}

	@Override
	public boolean isClosed() {
		return closed;
	}

	@Override
	public MediaType getMediaType() {
		return MessageHeaders.mediaType(headers);
	}

	@Override
	public Locale getLanguage() {
		return MessageHeaders.language(headers);
	}

	@Override
	public int getLength() {
		return MessageHeaders.length(headers);
	}

	@Override
	public Set<String> getAllowedMethods() {
		return MessageHeaders.allowedMethods(headers);
	}

	@Override
	public Map<String, NewCookie> getCookies() {
		return MessageHeaders.newCookies(headers);
	}

	@Override
	public EntityTag getEntityTag() {
		return MessageHeaders.entityTag(headers);
	}

	@Override
	public Date getDate() {
		return MessageHeaders.date(headers, HttpHeaders.DATE);
	}

	@Override
	public Date getLastModified() {
		return MessageHeaders.date(headers, HttpHeaders.LAST_MODIFIED);
	}

	@Override
	public URI getLocation() {
		return MessageHeaders.location(headers);
	}

	@Override
	public Set<Link> getLinks() {
		return MessageHeaders.links(headers);
	}

	@Override
	public boolean hasLink(String relation) {
		return getLink(relation) != null;
	}

	@Override
	public Link getLink(String relation) {
		return MessageHeaders.link(headers, relation);
	}

	@Override
	public Link.Builder getLinkBuilder(String relation) {
		Link link = getLink(relation);
		return link == null ? null : new LinkImpl.LinkBuilderImpl().link(link);
	}

	@Override
	public MultivaluedMap<String, Object> getMetadata() {
		return headers;
	}

	@Override
	public MultivaluedMap<String, String> getStringHeaders() {
		return Headers.toStrings(headers);
	}

	@Override
	public String getHeaderString(String name) {
		return MessageHeaders.string(headers, name);
	}
}
