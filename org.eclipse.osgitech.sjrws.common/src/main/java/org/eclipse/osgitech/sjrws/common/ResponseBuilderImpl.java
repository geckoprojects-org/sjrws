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

import java.lang.annotation.Annotation;
import java.net.URI;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.Response.StatusType;
import jakarta.ws.rs.core.Variant;

final class ResponseBuilderImpl extends ResponseBuilder {

	private StatusType status;
	private Object entity;
	private Annotation[] annotations;
	private Headers<Object> headers = new Headers<>();

	@Override
	public Response build() {
		StatusType effective = status != null ? status : entity == null ? Status.NO_CONTENT : Status.OK;
		Response response = new ResponseImpl(effective, headers, entity, annotations);
		status = null;
		entity = null;
		annotations = null;
		headers = new Headers<>();
		return response;
	}

	@Override
	public ResponseBuilder clone() {
		ResponseBuilderImpl copy = new ResponseBuilderImpl();
		copy.status = status;
		copy.entity = entity;
		copy.annotations = annotations;
		headers.forEach((name, values) -> copy.headers.addAll(name, values));
		return copy;
	}

	@Override
	public ResponseBuilder status(int code) {
		return status(checked(code), null);
	}

	@Override
	public ResponseBuilder status(int code, String reason) {
		checked(code);
		status = reason == null ? StatusLine.of(code) : new StatusLine(code, HeaderUtil.checked(reason));
		return this;
	}

	private static int checked(int code) {
		if (code < 100 || code > 599) {
			throw new IllegalArgumentException("Not a valid status code: " + code);
		}
		return code;
	}

	@Override
	public ResponseBuilder status(StatusType value) {
		if (value == null) {
			throw new IllegalArgumentException("Status must not be null");
		}
		status = value;
		return this;
	}

	@Override
	public ResponseBuilder entity(Object value) {
		entity = value;
		return this;
	}

	@Override
	public ResponseBuilder entity(Object value, Annotation[] entityAnnotations) {
		entity = value;
		annotations = entityAnnotations;
		return this;
	}

	@Override
	public ResponseBuilder allow(String... methods) {
		return allow(methods == null ? null : new LinkedHashSet<>(Arrays.asList(methods)));
	}

	@Override
	public ResponseBuilder allow(Set<String> methods) {
		return set(HttpHeaders.ALLOW, methods == null ? null : String.join(",", methods));
	}

	@Override
	public ResponseBuilder cacheControl(CacheControl value) {
		return set(HttpHeaders.CACHE_CONTROL, value);
	}

	@Override
	public ResponseBuilder encoding(String value) {
		return set(HttpHeaders.CONTENT_ENCODING, value);
	}

	@Override
	public ResponseBuilder header(String name, Object value) {
		if (value == null) {
			headers.remove(name);
		} else {
			headers.add(name, value);
		}
		return this;
	}

	@Override
	public ResponseBuilder replaceAll(MultivaluedMap<String, Object> values) {
		headers = new Headers<>();
		if (values != null) {
			values.forEach((name, list) -> headers.addAll(name, list));
		}
		return this;
	}

	@Override
	public ResponseBuilder language(String value) {
		return set(HttpHeaders.CONTENT_LANGUAGE, value);
	}

	@Override
	public ResponseBuilder language(Locale value) {
		return set(HttpHeaders.CONTENT_LANGUAGE, value);
	}

	@Override
	public ResponseBuilder type(MediaType value) {
		return set(HttpHeaders.CONTENT_TYPE, value);
	}

	@Override
	public ResponseBuilder type(String value) {
		return set(HttpHeaders.CONTENT_TYPE, value == null ? null : MediaTypes.parse(value));
	}

	@Override
	public ResponseBuilder variant(Variant variant) {
		if (variant == null) {
			type((MediaType) null);
			language((String) null);
			return encoding(null);
		}
		type(variant.getMediaType());
		language(variant.getLanguage());
		return encoding(variant.getEncoding());
	}

	@Override
	public ResponseBuilder contentLocation(URI value) {
		return set(HttpHeaders.CONTENT_LOCATION, value);
	}

	@Override
	public ResponseBuilder location(URI value) {
		return set(HttpHeaders.LOCATION, value);
	}

	@Override
	public ResponseBuilder cookie(NewCookie... cookies) {
		if (cookies == null) {
			headers.remove(HttpHeaders.SET_COOKIE);
		} else {
			for (NewCookie cookie : cookies) {
				headers.add(HttpHeaders.SET_COOKIE, cookie);
			}
		}
		return this;
	}

	@Override
	public ResponseBuilder expires(Date value) {
		return set(HttpHeaders.EXPIRES, value);
	}

	@Override
	public ResponseBuilder lastModified(Date value) {
		return set(HttpHeaders.LAST_MODIFIED, value);
	}

	@Override
	public ResponseBuilder tag(EntityTag value) {
		return set(HttpHeaders.ETAG, value);
	}

	@Override
	public ResponseBuilder tag(String value) {
		return set(HttpHeaders.ETAG, value == null ? null : new EntityTag(value));
	}

	@Override
	public ResponseBuilder variants(Variant... variants) {
		return variants(variants == null ? null : Arrays.asList(variants));
	}

	@Override
	public ResponseBuilder variants(List<Variant> variants) {
		if (variants == null) {
			return set(HttpHeaders.VARY, null);
		}
		String vary = Variants.vary(variants);
		return vary.isEmpty() ? this : set(HttpHeaders.VARY, vary);
	}

	@Override
	public ResponseBuilder links(Link... links) {
		if (links == null) {
			headers.remove(HttpHeaders.LINK);
		} else {
			for (Link link : links) {
				headers.add(HttpHeaders.LINK, link);
			}
		}
		return this;
	}

	@Override
	public ResponseBuilder link(URI uri, String rel) {
		return links(new LinkImpl.LinkBuilderImpl().uri(uri).rel(rel).build());
	}

	@Override
	public ResponseBuilder link(String uri, String rel) {
		return links(new LinkImpl.LinkBuilderImpl().uri(uri).rel(rel).build());
	}

	private ResponseBuilder set(String name, Object value) {
		if (value == null) {
			headers.remove(name);
		} else {
			headers.putSingle(name, value);
		}
		return this;
	}
}
