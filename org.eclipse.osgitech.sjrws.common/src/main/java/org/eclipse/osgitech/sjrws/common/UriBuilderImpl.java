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

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.osgitech.sjrws.common.UriUtil.Component;

import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriBuilderException;

/** URI builder. All parts are kept encoded, templates stay in place until they are resolved. */
public final class UriBuilderImpl extends UriBuilder {

	private static final Pattern URI_PATTERN = Pattern
			.compile("^(?:([^:/?#]+):)?(?://([^/?#]*))?([^?#]*)(?:\\?([^#]*))?(?:#(.*))?$", Pattern.DOTALL);
	private static final Pattern AUTHORITY = Pattern.compile("^(?:([^@]*)@)?(\\[[^\\]]*\\]|[^:]*)(?::(.*))?$");
	private static final Pattern SCHEME = Pattern.compile("[a-zA-Z][a-zA-Z0-9+.-]*");
	private static final char MASK = '\uE000';

	private String scheme;
	private String ssp;
	private String userInfo;
	private String host;
	private String port;
	private String path = "";
	private String query;
	private String fragment;

	public UriBuilderImpl() {
	}

	private UriBuilderImpl(UriBuilderImpl other) {
		scheme = other.scheme;
		ssp = other.ssp;
		userInfo = other.userInfo;
		host = other.host;
		port = other.port;
		path = other.path;
		query = other.query;
		fragment = other.fragment;
	}

	@Override
	public UriBuilder clone() {
		return new UriBuilderImpl(this);
	}

	@Override
	public UriBuilder uri(URI uri) {
		notNull(uri);
		return uri(uri.toString());
	}

	@Override
	public UriBuilder uri(String template) {
		notNull(template);
		if (template.startsWith(":")) {
			throw new IllegalArgumentException("The scheme is missing");
		}
		List<String> templates = new ArrayList<>();
		Matcher m = URI_PATTERN.matcher(mask(template, templates));
		if (!m.matches()) {
			throw new IllegalArgumentException("Not a valid URI template");
		}
		Function<Integer, String> group = i -> unmask(m.group(i), templates);
		if (m.group(1) != null) {
			String newScheme = group.apply(1);
			if (m.group(2) == null && !m.group(3).startsWith("/") && !m.group(3).isEmpty()) {
				scheme = newScheme;
				ssp = UriUtil.encode(template.substring(newScheme.length() + 1).split("#", 2)[0], Component.QUERY, true, true);
				fragment = m.group(5) == null ? fragment : group.apply(5);
				return this;
			}
			scheme(newScheme);
		}
		ssp = null;
		if (m.group(2) != null) {
			Matcher authority = AUTHORITY.matcher(m.group(2));
			if (!authority.matches()) {
				throw new IllegalArgumentException("Not a valid URI authority");
			}
			userInfo = authority.group(1) == null ? null
					: UriUtil.encode(unmask(authority.group(1), templates), Component.USER_INFO, true, true);
			host = authority.group(2).isEmpty() ? null : unmask(authority.group(2), templates);
			port = authority.group(3) == null || authority.group(3).isEmpty() ? null : unmask(authority.group(3), templates);
			if (port != null && port.charAt(0) != '{' && !port.chars().allMatch(Character::isDigit)) {
				throw new IllegalArgumentException("Not a valid port");
			}
		}
		if (!m.group(3).isEmpty()) {
			path = "";
			path = UriUtil.encode(group.apply(3), Component.PATH, true, true);
		}
		if (m.group(4) != null) {
			replaceQuery(group.apply(4));
		}
		if (m.group(5) != null) {
			fragment(group.apply(5));
		}
		return this;
	}

	/**
	 * Templates may contain any delimiter in their regular expression, so hide them while parsing. A character of the input
	 * which could be taken for one of the placeholders is hidden in the same way.
	 */
	private static String mask(String template, List<String> templates) {
		StringBuilder sb = new StringBuilder(template.length());
		for (int i = 0; i < template.length(); i++) {
			char c = template.charAt(i);
			int close = c == '{' ? UriUtil.closingBrace(template, i) : c >= MASK ? i : -1;
			if (close > 0 || c >= MASK) {
				if (MASK + templates.size() > Character.MAX_VALUE) {
					throw new IllegalArgumentException("The URI template has too many templates");
				}
				sb.append((char) (MASK + templates.size()));
				templates.add(template.substring(i, close + 1));
				i = close;
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	private static String unmask(String masked, List<String> templates) {
		if (masked == null || templates.isEmpty()) {
			return masked;
		}
		StringBuilder sb = new StringBuilder(masked.length() + 16);
		for (char c : masked.toCharArray()) {
			if (c >= MASK && c < MASK + templates.size()) {
				sb.append(templates.get(c - MASK));
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	@Override
	public UriBuilder scheme(String value) {
		if (value != null && value.indexOf('{') < 0 && !SCHEME.matcher(value).matches()) {
			throw new IllegalArgumentException("Not a valid scheme");
		}
		scheme = value;
		return this;
	}

	@Override
	public UriBuilder schemeSpecificPart(String value) {
		notNull(value);
		if (value.startsWith("/")) {
			String keepFragment = fragment;
			String keepScheme = scheme;
			userInfo = null;
			host = null;
			port = null;
			path = "";
			query = null;
			uri(value);
			scheme = keepScheme;
			fragment = keepFragment;
		} else {
			ssp = UriUtil.encode(value, Component.QUERY, true, true);
		}
		return this;
	}

	@Override
	public UriBuilder userInfo(String value) {
		hierarchical();
		userInfo = value == null ? null : UriUtil.encode(value, Component.USER_INFO, true, true);
		return this;
	}

	@Override
	public UriBuilder host(String value) {
		hierarchical();
		if (value != null && value.isEmpty()) {
			throw new IllegalArgumentException("Host must not be empty");
		}
		host = value == null ? null : UriUtil.encode(value, Component.HOST, true, true);
		return this;
	}

	@Override
	public UriBuilder port(int value) {
		hierarchical();
		if (value < -1) {
			throw new IllegalArgumentException("Not a valid port");
		}
		port = value == -1 ? null : String.valueOf(value);
		return this;
	}

	private void hierarchical() {
		if (ssp != null) {
			throw new IllegalStateException("The URI is opaque");
		}
	}

	@Override
	public UriBuilder replacePath(String value) {
		hierarchical();
		path = "";
		return value == null ? this : path(value);
	}

	@Override
	public UriBuilder path(String value) {
		notNull(value);
		hierarchical();
		append(UriUtil.encode(value, Component.PATH, true, true));
		return this;
	}

	private void append(String encoded) {
		if (encoded.isEmpty()) {
			return;
		}
		boolean trailing = path.endsWith("/");
		boolean leading = encoded.startsWith("/");
		if (path.isEmpty()) {
			path = encoded;
		} else if (trailing && leading) {
			path += encoded.substring(1);
		} else if (trailing || leading) {
			path += encoded;
		} else {
			path += '/' + encoded;
		}
	}

	@Override
	@SuppressWarnings("rawtypes")
	public UriBuilder path(Class resource) {
		notNull(resource);
		return path(pathOf(resource));
	}

	@Override
	@SuppressWarnings("rawtypes")
	public UriBuilder path(Class resource, String method) {
		notNull(resource);
		notNull(method);
		Method found = null;
		for (Method candidate : resource.getMethods()) {
			if (candidate.getName().equals(method) && !candidate.isSynthetic() && candidate.isAnnotationPresent(Path.class)) {
				if (found != null) {
					throw new IllegalArgumentException("More than one method with a path is named " + method);
				}
				found = candidate;
			}
		}
		if (found == null) {
			throw new IllegalArgumentException("There is no method with a path named " + method);
		}
		return path(pathOf(found));
	}

	@Override
	public UriBuilder path(Method method) {
		notNull(method);
		return path(pathOf(method));
	}

	private static String pathOf(AnnotatedElement element) {
		Path annotation = element.getAnnotation(Path.class);
		if (annotation == null) {
			throw new IllegalArgumentException("Not annotated with @Path: " + element);
		}
		return annotation.value();
	}

	@Override
	public UriBuilder segment(String... segments) {
		notNull((Object) segments);
		hierarchical();
		for (String segment : segments) {
			notNull(segment);
			String encoded = UriUtil.encode(segment, Component.PATH_SEGMENT, true, true);
			path = path.isEmpty() || path.endsWith("/") ? path + encoded : path + '/' + encoded;
		}
		return this;
	}

	@Override
	public UriBuilder replaceMatrix(String matrix) {
		int last = lastSegment();
		int semicolon = path.indexOf(';', last);
		if (semicolon >= 0) {
			path = path.substring(0, semicolon);
		}
		if (matrix != null) {
			path += ';' + UriUtil.encode(matrix.startsWith(";") ? matrix.substring(1) : matrix, Component.PATH_SEGMENT, true, true);
		}
		return this;
	}

	private int lastSegment() {
		List<String> templates = new ArrayList<>();
		String masked = mask(path, templates);
		int slash = masked.lastIndexOf('/');
		return slash < 0 ? 0 : unmask(masked.substring(0, slash), templates).length();
	}

	@Override
	public UriBuilder matrixParam(String name, Object... values) {
		notNull(name);
		notNull((Object) values);
		StringBuilder sb = new StringBuilder(path);
		for (Object value : values) {
			notNull(value);
			sb.append(';').append(UriUtil.encode(name, Component.MATRIX, true, true)).append('=')
					.append(UriUtil.encode(value.toString(), Component.MATRIX, true, true));
		}
		path = sb.toString();
		return this;
	}

	@Override
	public UriBuilder replaceMatrixParam(String name, Object... values) {
		notNull(name);
		int semicolon = path.indexOf(';', lastSegment());
		if (semicolon >= 0) {
			path = path.substring(0, semicolon) + removePairs(path.substring(semicolon + 1), ';', ";",
					UriUtil.encode(name, Component.MATRIX, true, true));
		}
		return values == null || values.length == 0 ? this : matrixParam(name, values);
	}

	private static String removePairs(String pairs, char separator, String prefix, String name) {
		StringBuilder sb = new StringBuilder();
		for (String pair : pairs.split(String.valueOf(separator))) {
			int eq = pair.indexOf('=');
			if (!pair.isEmpty() && !(eq < 0 ? pair : pair.substring(0, eq)).equals(name)) {
				sb.append(sb.isEmpty() ? prefix : String.valueOf(separator)).append(pair);
			}
		}
		return sb.toString();
	}

	@Override
	public UriBuilder replaceQuery(String value) {
		hierarchical();
		query = value == null || value.isEmpty() ? null
				: UriUtil.encode(value.replace(" ", "%20"), Component.QUERY, true, true);
		return this;
	}

	@Override
	public UriBuilder queryParam(String name, Object... values) {
		notNull(name);
		notNull((Object) values);
		hierarchical();
		StringBuilder sb = new StringBuilder(query == null ? "" : query);
		for (Object value : values) {
			notNull(value);
			if (!sb.isEmpty()) {
				sb.append('&');
			}
			sb.append(UriUtil.encode(name, Component.QUERY_PARAM, true, true)).append('=')
					.append(UriUtil.encode(value.toString(), Component.QUERY_PARAM, true, true));
		}
		query = sb.isEmpty() ? null : sb.toString();
		return this;
	}

	@Override
	public UriBuilder replaceQueryParam(String name, Object... values) {
		notNull(name);
		hierarchical();
		if (query != null) {
			query = removePairs(query, '&', "", UriUtil.encode(name, Component.QUERY_PARAM, true, true));
			if (query.isEmpty()) {
				query = null;
			}
		}
		return values == null || values.length == 0 ? this : queryParam(name, values);
	}

	@Override
	public UriBuilder fragment(String value) {
		fragment = value == null ? null : UriUtil.encode(value, Component.FRAGMENT, true, true);
		return this;
	}

	@Override
	public UriBuilder resolveTemplate(String name, Object value) {
		return resolveTemplate(name, value, true);
	}

	@Override
	public UriBuilder resolveTemplate(String name, Object value, boolean encodeSlashInPath) {
		notNull(name);
		notNull(value);
		return resolveTemplates(Map.of(name, value), encodeSlashInPath);
	}

	@Override
	public UriBuilder resolveTemplateFromEncoded(String name, Object value) {
		notNull(name);
		notNull(value);
		return resolveTemplatesFromEncoded(Map.of(name, value));
	}

	@Override
	public UriBuilder resolveTemplates(Map<String, Object> values) {
		return resolveTemplates(values, true);
	}

	@Override
	public UriBuilder resolveTemplates(Map<String, Object> values, boolean encodeSlashInPath) {
		return resolve(checked(values), encodeSlashInPath, false);
	}

	@Override
	public UriBuilder resolveTemplatesFromEncoded(Map<String, Object> values) {
		return resolve(checked(values), false, true);
	}

	private static Map<String, Object> checked(Map<String, ?> values) {
		notNull(values);
		Map<String, Object> copy = new HashMap<>();
		values.forEach((name, value) -> {
			notNull(name);
			notNull(value);
			copy.put(name, value);
		});
		return copy;
	}

	private UriBuilder resolve(Map<String, Object> values, boolean encodeSlash, boolean encoded) {
		Function<String, String> lookup = name -> values.containsKey(name) ? values.get(name).toString() : null;
		scheme = expand(scheme, lookup, Component.SCHEME, encoded, false);
		ssp = expand(ssp, lookup, Component.QUERY, encoded, false);
		userInfo = expand(userInfo, lookup, Component.USER_INFO, encoded, false);
		host = expand(host, lookup, Component.HOST, encoded, false);
		port = expand(port, lookup, Component.HOST, encoded, false);
		path = expand(path, lookup, encodeSlash ? Component.PATH_SEGMENT : Component.PATH, encoded, false);
		query = expand(query, lookup, Component.QUERY_PARAM, encoded, false);
		fragment = expand(fragment, lookup, Component.FRAGMENT, encoded, false);
		return this;
	}

	private static String expand(String text, Function<String, String> lookup, Component component, boolean encoded,
			boolean strict) {
		if (text == null || text.indexOf('{') < 0) {
			return text;
		}
		StringBuilder sb = new StringBuilder(text.length() + 16);
		for (int i = 0; i < text.length(); i++) {
			int close = text.charAt(i) == '{' ? UriUtil.closingBrace(text, i) : -1;
			if (close < 0) {
				sb.append(text.charAt(i));
				continue;
			}
			String value = lookup.apply(templateName(text.substring(i + 1, close)));
			if (value != null) {
				sb.append(UriUtil.encode(value, component, encoded, false));
			} else if (strict) {
				throw new IllegalArgumentException("No value for template " + text.substring(i, close + 1));
			} else {
				sb.append(text, i, close + 1);
			}
			i = close;
		}
		return sb.toString();
	}

	static String templateName(String template) {
		int colon = template.indexOf(':');
		return (colon < 0 ? template : template.substring(0, colon)).trim();
	}

	@Override
	public URI buildFromMap(Map<String, ?> values) {
		return buildFromMap(values, true);
	}

	@Override
	public URI buildFromMap(Map<String, ?> values, boolean encodeSlashInPath) {
		return build(checked(values), encodeSlashInPath, false);
	}

	@Override
	public URI buildFromEncodedMap(Map<String, ?> values) {
		return build(checked(values), false, true);
	}

	@Override
	public URI build(Object... values) {
		return build(values, true);
	}

	@Override
	public URI build(Object[] values, boolean encodeSlashInPath) {
		return build(positional(values), encodeSlashInPath, false);
	}

	@Override
	public URI buildFromEncoded(Object... values) {
		return build(positional(values), false, true);
	}

	private Map<String, Object> positional(Object[] values) {
		notNull((Object) values);
		Map<String, Object> result = new LinkedHashMap<>();
		int[] next = { 0 };
		for (String part : new String[] { scheme, ssp, userInfo, host, port, path, query, fragment }) {
			expand(part, name -> {
				if (!result.containsKey(name)) {
					if (next[0] >= values.length) {
						throw new IllegalArgumentException("There are more templates than values");
					}
					notNull(values[next[0]]);
					result.put(name, values[next[0]++]);
				}
				return "";
			}, Component.PATH, true, true);
		}
		for (Object value : values) {
			notNull(value);
		}
		return result;
	}

	private URI build(Map<String, Object> values, boolean encodeSlash, boolean encoded) {
		UriBuilderImpl copy = new UriBuilderImpl(this);
		copy.resolve(values, encodeSlash, encoded);
		String text = copy.toTemplate();
		if (text.indexOf('{') >= 0) {
			throw new IllegalArgumentException("Not all templates have a value: " + text);
		}
		try {
			URI uri = URI.create(text);
			if (copy.host == null && (copy.userInfo != null || copy.port != null)) {
				throw new UriBuilderException("The host is missing");
			}
			return uri;
		} catch (IllegalArgumentException e) {
			throw new UriBuilderException("Not a valid URI", e);
		}
	}

	@Override
	public String toTemplate() {
		StringBuilder sb = new StringBuilder(64);
		if (scheme != null) {
			sb.append(scheme).append(':');
		}
		if (ssp != null) {
			sb.append(ssp);
		} else {
			boolean authority = host != null || userInfo != null || port != null;
			if (authority) {
				sb.append("//");
				if (userInfo != null) {
					sb.append(userInfo).append('@');
				}
				if (host != null) {
					sb.append(host);
				}
				if (port != null) {
					sb.append(':').append(port);
				}
			}
			if (authority && !path.isEmpty() && !path.startsWith("/")) {
				sb.append('/');
			}
			sb.append(path);
			if (query != null) {
				sb.append('?').append(query);
			}
		}
		if (fragment != null) {
			sb.append('#').append(fragment);
		}
		return sb.toString();
	}

	@Override
	public String toString() {
		return toTemplate();
	}

	private static void notNull(Object value) {
		if (value == null) {
			throw new IllegalArgumentException("Argument must not be null");
		}
	}
}
