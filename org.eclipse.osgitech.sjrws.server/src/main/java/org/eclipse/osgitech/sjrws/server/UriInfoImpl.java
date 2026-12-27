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

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.regex.Matcher;

import org.eclipse.osgitech.sjrws.common.UriBuilderImpl;
import org.eclipse.osgitech.sjrws.common.UriUtil;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.PathSegment;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;

/** URI of a request with the state of the matching. */
final class UriInfoImpl implements UriInfo {

	private record Segment(String getPath, MultivaluedMap<String, String> getMatrixParameters, String text)
			implements PathSegment {

		@Override
		public String toString() {
			return text;
		}
	}

	/** Position of a path parameter as indexes of the path segments. */
	private record Position(int first, int last) {
	}

	private final URI baseUri;
	/** Parsed when somebody asks for it, if its text is known to be valid. Any thread can do that. */
	private volatile URI requestUri;
	private final String origin;
	private final String rawPath;
	private final String rawQuery;
	private final String path;
	private List<PathSegment> rawSegments;
	private final MultivaluedMap<String, String> pathParameters = new MultivaluedHashMap<>();
	private final MultivaluedMap<String, Position> positions = new MultivaluedHashMap<>();
	private final LinkedList<String> matchedUris = new LinkedList<>();
	private final LinkedList<Object> matchedResources = new LinkedList<>();
	private final StringBuilder matchedTemplate = new StringBuilder();
	private List<PathSegment> segments;
	private MultivaluedMap<String, String> query;

	/** @param path the normalized path relative to the base URI, with leading slash */
	UriInfoImpl(URI baseUri, URI requestUri, String path) {
		this(baseUri, requestUri, null, null, requestUri.getRawQuery(), path);
	}

	/**
	 * @param requestUri {@code null} if origin, raw path and query are certain to form a valid URI
	 * @param rawQuery   the query as it is in the URI, {@code null} for none
	 * @param path       the normalized path relative to the base URI, with leading slash
	 */
	UriInfoImpl(URI baseUri, URI requestUri, String origin, String rawPath, String rawQuery, String path) {
		this.baseUri = baseUri;
		this.requestUri = requestUri;
		this.origin = origin;
		this.rawPath = rawPath;
		this.rawQuery = rawQuery;
		this.path = path;
	}

	private URI requestUri() {
		URI uri = requestUri;
		if (uri == null) {
			uri = URI.create(ServerRequest.text(origin, rawPath, rawQuery));
			requestUri = uri;
		}
		return uri;
	}

	private List<PathSegment> segments(boolean decode) {
		String relative = path.startsWith("/") ? path.substring(1) : path;
		List<PathSegment> result = new ArrayList<>();
		for (String segment : relative.split("/", -1)) {
			int semicolon = segment.indexOf(';');
			String name = semicolon < 0 ? segment : segment.substring(0, semicolon);
			result.add(new Segment(decode ? UriUtil.decode(name, false) : name,
					UriUtil.parsePairs(semicolon < 0 ? null : segment.substring(semicolon + 1), ';', decode, false), segment));
		}
		return Collections.unmodifiableList(result);
	}

	/** The path without matrix parameters, which are ignored by the matching. */
	String matchingPath() {
		if (path.indexOf(';') < 0) {
			return path;
		}
		StringBuilder sb = new StringBuilder(path.length());
		for (PathSegment segment : getPathSegments(false)) {
			sb.append('/').append(segment.getPath());
		}
		return sb.toString();
	}

	/** Records a match which starts at the given offset of the matching path. */
	void matched(PathPattern pattern, Matcher matcher, String matchingPath, int offset) {
		for (int i = 0; i < pattern.names().size(); i++) {
			int group = pattern.group(i);
			String value = matcher.group(group);
			pathParameters.addFirst(pattern.names().get(i), value);
			int first = segmentIndex(matchingPath, offset + matcher.start(group));
			int last = segmentIndex(matchingPath, offset + Math.max(matcher.start(group), matcher.end(group) - 1));
			positions.addFirst(pattern.names().get(i), new Position(first, last));
		}
		if (!pattern.template().isEmpty()) {
			matchedTemplate.append('/').append(pattern.template());
		}
		int end = offset + pattern.tailStart(matcher);
		String uri = end == 0 ? "" : matchingPath.substring(1, end);
		if (matchedUris.isEmpty() || !matchedUris.getFirst().equals(uri)) {
			matchedUris.addFirst(uri);
		}
	}

	private static int segmentIndex(String path, int position) {
		int index = -1;
		for (int i = 0; i <= position && i < path.length(); i++) {
			if (path.charAt(i) == '/') {
				index++;
			}
		}
		return Math.max(0, index);
	}

	void matchedResource(Object resource) {
		matchedResources.addFirst(resource);
	}

	void prependTemplate(String applicationPath) {
		matchedTemplate.insert(0, applicationPath);
	}

	/** The segments which a path parameter matched. */
	List<PathSegment> segmentsOf(String name, boolean decode) {
		Position position = positions.getFirst(name);
		if (position == null) {
			return List.of();
		}
		List<PathSegment> all = getPathSegments(decode);
		return all.subList(position.first(), Math.min(all.size(), position.last() + 1));
	}

	@Override
	public String getPath() {
		return getPath(true);
	}

	@Override
	public String getPath(boolean decode) {
		return decode ? UriUtil.decode(path, false) : path;
	}

	@Override
	public List<PathSegment> getPathSegments() {
		return getPathSegments(true);
	}

	@Override
	public List<PathSegment> getPathSegments(boolean decode) {
		if (!decode) {
			if (rawSegments == null) {
				rawSegments = segments(false);
			}
			return rawSegments;
		}
		if (segments == null) {
			segments = segments(true);
		}
		return segments;
	}

	@Override
	public URI getRequestUri() {
		return requestUri();
	}

	@Override
	public UriBuilder getRequestUriBuilder() {
		return new UriBuilderImpl().uri(requestUri());
	}

	@Override
	public URI getAbsolutePath() {
		URI request = requestUri();
		String uri = request.toString();
		int question = uri.indexOf('?');
		return question < 0 ? request : URI.create(uri.substring(0, question));
	}

	@Override
	public UriBuilder getAbsolutePathBuilder() {
		return new UriBuilderImpl().uri(getAbsolutePath());
	}

	@Override
	public URI getBaseUri() {
		return baseUri;
	}

	@Override
	public UriBuilder getBaseUriBuilder() {
		return new UriBuilderImpl().uri(baseUri);
	}

	@Override
	public MultivaluedMap<String, String> getPathParameters() {
		return getPathParameters(true);
	}

	@Override
	public MultivaluedMap<String, String> getPathParameters(boolean decode) {
		MultivaluedMap<String, String> result = new MultivaluedHashMap<>();
		pathParameters.forEach((name, values) -> {
			for (String value : values) {
				result.add(name, value == null ? "" : decode ? UriUtil.decode(value, false) : value);
			}
		});
		return result;
	}

	String pathParameter(String name, boolean decode) {
		String value = pathParameters.getFirst(name);
		return value == null ? null : decode ? UriUtil.decode(value, false) : value;
	}

	List<String> pathParameterValues(String name, boolean decode) {
		List<String> values = pathParameters.get(name);
		if (values == null) {
			return null;
		}
		if (values.size() == 1 && values.get(0) != null) {
			// the usual case without a stream
			String value = values.get(0);
			return List.of(decode ? UriUtil.decode(value, false) : value);
		}
		return values.stream().map(v -> decode ? UriUtil.decode(v, false) : v).toList();
	}

	@Override
	public MultivaluedMap<String, String> getQueryParameters() {
		if (query == null) {
			query = UriUtil.parseQuery(rawQuery, true);
		}
		return query;
	}

	@Override
	public MultivaluedMap<String, String> getQueryParameters(boolean decode) {
		return decode ? getQueryParameters() : UriUtil.parseQuery(rawQuery, false);
	}

	@Override
	public List<String> getMatchedURIs() {
		return getMatchedURIs(true);
	}

	@Override
	public List<String> getMatchedURIs(boolean decode) {
		return matchedUris.stream().map(u -> decode ? UriUtil.decode(u, false) : u).toList();
	}

	@Override
	public List<Object> getMatchedResources() {
		return Collections.unmodifiableList(matchedResources);
	}

	@Override
	public String getMatchedResourceTemplate() {
		return matchedTemplate.toString();
	}

	@Override
	public URI resolve(URI uri) {
		return UriUtil.resolve(baseUri, uri);
	}

	@Override
	public URI relativize(URI uri) {
		return UriUtil.relativize(requestUri(), UriUtil.resolve(baseUri, uri));
	}
}
