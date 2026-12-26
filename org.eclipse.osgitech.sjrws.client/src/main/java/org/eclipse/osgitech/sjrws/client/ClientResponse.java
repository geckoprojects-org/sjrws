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

import java.io.InputStream;
import java.net.URI;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.MessageHeaders;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;
import org.eclipse.osgitech.sjrws.common.StatusLine;

import jakarta.ws.rs.client.ClientResponseContext;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response.StatusType;

/** A response as seen by the client filters. */
final class ClientResponse implements ClientResponseContext {

	private final ResponseImpl response;

	ClientResponse(ResponseImpl response) {
		this.response = response;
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

	/** Received headers are strings already, and changes have to be visible in the response. */
	@Override
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public MultivaluedMap<String, String> getHeaders() {
		MultivaluedMap<String, Object> headers = response.getMetadata();
		headers.replaceAll((name, values) -> values.stream().allMatch(String.class::isInstance) ? values
				: (List) Headers.toStrings(headers).get(name));
		return (MultivaluedMap) headers;
	}

	@Override
	public String getHeaderString(String name) {
		return response.getHeaderString(name);
	}

	/** Part of Jakarta REST 5.0, therefore without {@code @Override}. */
	public String getHeaderString(String name, String separator) {
		return MessageHeaders.string(response.getMetadata(), name, separator);
	}

	@Override
	public boolean containsHeaderString(String name, String separatorRegex, Predicate<String> predicate) {
		return MessageHeaders.contains(response.getMetadata(), name, separatorRegex, predicate);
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
		return response.hasEntity();
	}

	@Override
	public InputStream getEntityStream() {
		return response.getEntityStream();
	}

	@Override
	public void setEntityStream(InputStream stream) {
		response.setEntityStream(stream);
	}
}
