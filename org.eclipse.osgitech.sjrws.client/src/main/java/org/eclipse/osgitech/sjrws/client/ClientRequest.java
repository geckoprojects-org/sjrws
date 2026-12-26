/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.URI;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.MessageHeaders;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.GenericEntity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Variant;

/** A request as seen by the client filters. */
final class ClientRequest implements ClientRequestContext {

	/** Forwards to the connection, which is only known when the entity is written. */
	private static final class Target extends OutputStream {

		private OutputStream out = OutputStream.nullOutputStream();

		@Override
		public void write(int b) throws IOException {
			out.write(b);
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			out.write(bytes, offset, length);
		}

		@Override
		public void flush() throws IOException {
			out.flush();
		}

		@Override
		public void close() throws IOException {
			out.close();
		}
	}

	private final ClientImpl client;
	private final ClientRuntime runtime;
	private final MultivaluedMap<String, Object> headers;
	private final Map<String, Object> properties;
	private final Target target = new Target();
	private OutputStream entityStream = target;
	private URI uri;
	private String method;
	private Object entity;
	private Type entityType;
	private Annotation[] annotations = ResponseImpl.NO_ANNOTATIONS;
	private Response abortResponse;

	ClientRequest(ClientImpl client, ClientRuntime runtime, URI uri, String method, MultivaluedMap<String, Object> headers,
			Entity<?> entity, Map<String, Object> properties) {
		this.client = client;
		this.runtime = runtime;
		this.uri = uri;
		this.method = method;
		this.headers = headers;
		this.properties = properties;
		if (entity != null) {
			setEntity(entity.getEntity());
			annotations = entity.getAnnotations() == null ? ResponseImpl.NO_ANNOTATIONS : entity.getAnnotations();
			Variant variant = entity.getVariant();
			if (variant != null) {
				put(HttpHeaders.CONTENT_TYPE, variant.getMediaType());
				put(HttpHeaders.CONTENT_LANGUAGE, variant.getLanguage());
				put(HttpHeaders.CONTENT_ENCODING, variant.getEncoding());
			}
		}
	}

	private void put(String name, Object value) {
		if (value != null) {
			headers.putSingle(name, value);
		}
	}

	Response abortResponse() {
		return abortResponse;
	}

	Map<String, Object> properties() {
		return properties;
	}

	void target(OutputStream out) {
		target.out = out;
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
	public URI getUri() {
		return uri;
	}

	@Override
	public void setUri(URI value) {
		uri = value;
	}

	@Override
	public String getMethod() {
		return method;
	}

	@Override
	public void setMethod(String value) {
		method = value;
	}

	@Override
	public MultivaluedMap<String, Object> getHeaders() {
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

	/** Part of Jakarta REST 5.0, therefore without {@code @Override}. */
	public String getHeaderString(String name, String separator) {
		return MessageHeaders.string(headers, name, separator);
	}

	@Override
	public boolean containsHeaderString(String name, String separatorRegex, Predicate<String> predicate) {
		return MessageHeaders.contains(headers, name, separatorRegex, predicate);
	}

	@Override
	public Date getDate() {
		return MessageHeaders.date(headers, HttpHeaders.DATE);
	}

	@Override
	public Locale getLanguage() {
		return MessageHeaders.language(headers);
	}

	@Override
	public MediaType getMediaType() {
		return MessageHeaders.mediaType(headers);
	}

	@Override
	public List<MediaType> getAcceptableMediaTypes() {
		return MessageHeaders.acceptableMediaTypes(headers);
	}

	@Override
	public List<Locale> getAcceptableLanguages() {
		return MessageHeaders.acceptableLanguages(headers);
	}

	@Override
	public Map<String, Cookie> getCookies() {
		return MessageHeaders.cookies(headers);
	}

	@Override
	public boolean hasEntity() {
		return entity != null;
	}

	@Override
	public Object getEntity() {
		return entity;
	}

	@Override
	public Class<?> getEntityClass() {
		return entity == null ? null : entity.getClass();
	}

	@Override
	public Type getEntityType() {
		return entityType;
	}

	@Override
	public void setEntity(Object value) {
		if (value instanceof GenericEntity<?> generic) {
			entity = generic.getEntity();
			entityType = generic.getType();
		} else {
			entity = value;
			entityType = value == null ? null : value.getClass();
		}
	}

	@Override
	public void setEntity(Object value, Annotation[] newAnnotations, MediaType mediaType) {
		setEntity(value);
		annotations = newAnnotations == null ? ResponseImpl.NO_ANNOTATIONS : newAnnotations;
		put(HttpHeaders.CONTENT_TYPE, mediaType);
	}

	@Override
	public Annotation[] getEntityAnnotations() {
		return annotations;
	}

	@Override
	public OutputStream getEntityStream() {
		return entityStream;
	}

	@Override
	public void setEntityStream(OutputStream stream) {
		entityStream = stream;
	}

	@Override
	public Client getClient() {
		return client;
	}

	@Override
	public Configuration getConfiguration() {
		return runtime.config();
	}

	@Override
	public void abortWith(Response response) {
		abortResponse = response;
	}
}
