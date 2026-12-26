/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.URI;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.eclipse.osgitech.sjrws.common.MessageHeaders;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;
import org.eclipse.osgitech.sjrws.common.StatusLine;

import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response.StatusType;

/** The response as seen by the response filters. */
final class ServerResponse implements ContainerResponseContext {

	private final ResponseImpl response;
	private OutputStream entityStream;

	ServerResponse(ResponseImpl response, OutputStream entityStream) {
		this.response = response;
		this.entityStream = entityStream;
	}

	@Override
	public int getStatus() {
		return response.getStatus();
	}

	@Override
	public void setStatus(int code) {
		response.setStatus(StatusLine.of(code));
	}

	@Override
	public StatusType getStatusInfo() {
		return response.getStatusInfo();
	}

	@Override
	public void setStatusInfo(StatusType status) {
		response.setStatus(status);
	}

	@Override
	public MultivaluedMap<String, Object> getHeaders() {
		return response.getMetadata();
	}

	@Override
	public MultivaluedMap<String, String> getStringHeaders() {
		return response.getStringHeaders();
	}

	@Override
	public String getHeaderString(String name) {
		return response.getHeaderString(name);
	}

	/** Part of Jakarta REST 5.0, therefore without {@code @Override}. */
	public String getHeaderString(String name, String separator) {
		return MessageHeaders.string(getHeaders(), name, separator);
	}

	@Override
	public boolean containsHeaderString(String name, String separatorRegex, Predicate<String> predicate) {
		return MessageHeaders.contains(getHeaders(), name, separatorRegex, predicate);
	}

	@Override
	public Set<String> getAllowedMethods() {
		return response.getAllowedMethods();
	}

	@Override
	public Date getDate() {
		return response.getDate();
	}

	@Override
	public Locale getLanguage() {
		return response.getLanguage();
	}

	@Override
	public int getLength() {
		return response.getLength();
	}

	@Override
	public MediaType getMediaType() {
		return response.getMediaType();
	}

	@Override
	public Map<String, NewCookie> getCookies() {
		return response.getCookies();
	}

	@Override
	public EntityTag getEntityTag() {
		return response.getEntityTag();
	}

	@Override
	public Date getLastModified() {
		return response.getLastModified();
	}

	@Override
	public URI getLocation() {
		return response.getLocation();
	}

	@Override
	public Set<Link> getLinks() {
		return response.getLinks();
	}

	@Override
	public boolean hasLink(String relation) {
		return response.hasLink(relation);
	}

	@Override
	public Link getLink(String relation) {
		return response.getLink(relation);
	}

	@Override
	public Link.Builder getLinkBuilder(String relation) {
		return response.getLinkBuilder(relation);
	}

	@Override
	public boolean hasEntity() {
		return response.getEntity() != null;
	}

	@Override
	public Object getEntity() {
		return response.getEntity();
	}

	@Override
	public Class<?> getEntityClass() {
		return hasEntity() ? response.getEntity().getClass() : null;
	}

	@Override
	public Type getEntityType() {
		return response.getEntityType();
	}

	@Override
	public void setEntity(Object entity) {
		response.setEntity(entity);
	}

	@Override
	public void setEntity(Object entity, Annotation[] annotations, MediaType mediaType) {
		response.setEntity(entity, annotations);
		if (mediaType == null) {
			getHeaders().remove(HttpHeaders.CONTENT_TYPE);
		} else {
			getHeaders().putSingle(HttpHeaders.CONTENT_TYPE, mediaType);
		}
	}

	@Override
	public Annotation[] getEntityAnnotations() {
		return response.getEntityAnnotations();
	}

	@Override
	public OutputStream getEntityStream() {
		return entityStream;
	}

	@Override
	public void setEntityStream(OutputStream stream) {
		entityStream = stream;
	}
}
