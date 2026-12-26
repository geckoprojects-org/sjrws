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

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriBuilderException;

final class LinkImpl extends Link {

	private final URI uri;
	private final Map<String, String> params;

	LinkImpl(URI uri, Map<String, String> params) {
		this.uri = uri;
		this.params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
	}

	static Link parse(String value) {
		return new LinkBuilderImpl().link(value).build();
	}

	static String format(Link link) {
		StringBuilder sb = new StringBuilder().append('<').append(link.getUri()).append('>');
		// the link can be one of another implementation, whose names nobody checked
		link.getParams().forEach((name, value) -> sb.append("; ").append(token(name)).append('=').append(HeaderUtil.quote(value)));
		return sb.toString();
	}

	private static String token(String name) {
		if (!HeaderUtil.isToken(name)) {
			throw new IllegalArgumentException("The name of a link parameter is not a token (RFC 9110, 5.6.2)."
					+ " The parameter is not used, because other characters could add parameters or links to the header."
					+ " Use only letters, digits and !#$%&'*+-.^_`|~ in the name.");
		}
		return name;
	}

	@Override
	public URI getUri() {
		return uri;
	}

	@Override
	public UriBuilder getUriBuilder() {
		return new UriBuilderImpl().uri(uri);
	}

	@Override
	public String getRel() {
		return params.get(REL);
	}

	@Override
	public List<String> getRels() {
		String rel = getRel();
		return rel == null ? List.of() : List.of(rel.trim().split("\\s+"));
	}

	@Override
	public String getTitle() {
		return params.get(TITLE);
	}

	@Override
	public String getType() {
		return params.get(TYPE);
	}

	@Override
	public Map<String, String> getParams() {
		return params;
	}

	@Override
	public String toString() {
		return format(this);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof Link link && uri.equals(link.getUri()) && params.equals(link.getParams());
	}

	@Override
	public int hashCode() {
		return Objects.hash(uri, params);
	}

	static final class LinkBuilderImpl implements Link.Builder {

		private UriBuilder uri = new UriBuilderImpl();
		private URI baseUri;
		private Map<String, String> params = new LinkedHashMap<>();

		@Override
		public Link.Builder link(Link link) {
			uri = new UriBuilderImpl().uri(link.getUri());
			params = new LinkedHashMap<>(link.getParams());
			return this;
		}

		@Override
		public Link.Builder link(String link) {
			String value = link.trim();
			int end = value.indexOf('>');
			if (!value.startsWith("<") || end < 0) {
				throw new IllegalArgumentException("Not a valid link header");
			}
			uri(value.substring(1, end).trim());
			for (String part : HeaderUtil.split(value.substring(end + 1), ';')) {
				// a parameter needs no value (RFC 8288, 3)
				int eq = part.indexOf('=');
				String name = name((eq < 0 ? part : part.substring(0, eq)).trim());
				if (!HeaderUtil.isToken(name)) {
					throw new IllegalArgumentException("Not a valid link parameter");
				}
				params.put(name, eq < 0 ? "" : HeaderUtil.unquote(part.substring(eq + 1)));
			}
			return this;
		}

		/** Names are not case-sensitive, but only the known ones have a standard form. */
		private static String name(String name) {
			String lower = name.toLowerCase(Locale.ROOT);
			return lower.equals(Link.REL) || lower.equals(Link.TITLE) || lower.equals(Link.TYPE) ? lower : name;
		}

		@Override
		public Link.Builder uri(URI value) {
			uri = new UriBuilderImpl().uri(value);
			return this;
		}

		@Override
		public Link.Builder uri(String value) {
			uri = new UriBuilderImpl().uri(value);
			return this;
		}

		@Override
		public Link.Builder baseUri(URI value) {
			baseUri = value;
			return this;
		}

		@Override
		public Link.Builder baseUri(String value) {
			baseUri = URI.create(value);
			return this;
		}

		@Override
		public Link.Builder uriBuilder(UriBuilder value) {
			uri = value.clone();
			return this;
		}

		@Override
		public Link.Builder rel(String rel) {
			String old = params.get(REL);
			params.put(REL, old == null ? rel : old + ' ' + rel);
			return this;
		}

		@Override
		public Link.Builder title(String title) {
			return param(TITLE, title);
		}

		@Override
		public Link.Builder type(String type) {
			return param(TYPE, type);
		}

		@Override
		public Link.Builder param(String name, String value) {
			if (name == null || value == null) {
				throw new IllegalArgumentException("Name and value must not be null");
			}
			params.put(token(name), value);
			return this;
		}

		@Override
		public Link build(Object... values) throws UriBuilderException {
			return new LinkImpl(resolved(values), params);
		}

		@Override
		public Link buildRelativized(URI other, Object... values) {
			return new LinkImpl(UriUtil.relativize(other, resolved(values)), params);
		}

		private URI resolved(Object... values) {
			if (values == null) {
				throw new IllegalArgumentException("Values must not be null");
			}
			URI result = uri.build(values);
			return result.isAbsolute() || baseUri == null ? result : UriUtil.resolve(baseUri, result);
		}
	}
}
