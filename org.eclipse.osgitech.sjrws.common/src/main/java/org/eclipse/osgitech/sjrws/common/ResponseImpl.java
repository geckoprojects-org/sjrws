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
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.Reader;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.URI;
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

	/** The response itself, or a copy of one which was not created by this implementation. */
	public static ResponseImpl of(Response response) {
		if (response instanceof ResponseImpl impl) {
			return impl;
		}
		Headers<Object> headers = new Headers<>();
		headers.putAll(response.getMetadata());
		return new ResponseImpl(response.getStatusInfo(), headers, response.getEntity(), null);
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
		InputStream in = buffer == null ? stream : new ByteArrayInputStream(buffer);
		consumed = true;
		boolean streaming = InputStream.class.isAssignableFrom(type) || Reader.class.isAssignableFrom(type)
				|| AutoCloseable.class.isAssignableFrom(type);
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
				buffer = stream.readAllBytes();
			} catch (IOException e) {
				throw new ProcessingException(e);
			} finally {
				closeStream();
			}
		}
		return true;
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
