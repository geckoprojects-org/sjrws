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
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;

/** Typed access to the values of a header map, shared by all request and response classes. */
public final class MessageHeaders {

	private MessageHeaders() {
	}

	public static String string(MultivaluedMap<String, ?> headers, String name) {
		return HeaderUtil.join(headers.get(name));
	}

	public static String string(MultivaluedMap<String, ?> headers, String name, String separator) {
		return HeaderUtil.join(headers.get(name), separator);
	}

	/** Tells whether one of the values, split at the regular expression, matches. */
	public static boolean contains(MultivaluedMap<String, ?> headers, String name, String separatorRegex,
			Predicate<String> predicate) {
		String value = string(headers, name);
		if (value == null) {
			return false;
		}
		for (String element : value.split(separatorRegex)) {
			if (predicate.test(element.trim())) {
				return true;
			}
		}
		return false;
	}

	public static MediaType mediaType(MultivaluedMap<String, ?> headers) {
		Object value = headers.getFirst(HttpHeaders.CONTENT_TYPE);
		return value == null ? null : value instanceof MediaType type ? type : MediaTypes.parse(HeaderUtil.asString(value));
	}

	public static Locale language(MultivaluedMap<String, ?> headers) {
		Object value = headers.getFirst(HttpHeaders.CONTENT_LANGUAGE);
		return value == null ? null : value instanceof Locale locale ? locale : Locale.forLanguageTag(HeaderUtil.asString(value).trim());
	}

	public static int length(MultivaluedMap<String, ?> headers) {
		long length = contentLength(headers);
		return length > Integer.MAX_VALUE ? -1 : (int) length;
	}

	public static long contentLength(MultivaluedMap<String, ?> headers) {
		Object value = headers.getFirst(HttpHeaders.CONTENT_LENGTH);
		if (value == null) {
			return -1;
		}
		try {
			return Long.parseLong(HeaderUtil.asString(value).trim());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("Not a valid content length", e);
		}
	}

	public static Date date(MultivaluedMap<String, ?> headers, String name) {
		Object value = headers.getFirst(name);
		return value == null ? null : value instanceof Date date ? date : HeaderDelegates.parseDate(HeaderUtil.asString(value));
	}

	public static Set<String> allowedMethods(MultivaluedMap<String, ?> headers) {
		Set<String> result = new LinkedHashSet<>();
		String allow = string(headers, HttpHeaders.ALLOW);
		if (allow != null) {
			HeaderUtil.split(allow, ',').forEach(m -> result.add(m.toUpperCase(Locale.ROOT)));
		}
		return result;
	}

	public static EntityTag entityTag(MultivaluedMap<String, ?> headers) {
		Object value = headers.getFirst(HttpHeaders.ETAG);
		return value == null ? null : value instanceof EntityTag tag ? tag : (EntityTag) HeaderDelegates.find(EntityTag.class).fromString(HeaderUtil.asString(value));
	}

	public static URI location(MultivaluedMap<String, ?> headers) {
		Object value = headers.getFirst(HttpHeaders.LOCATION);
		return value == null ? null : value instanceof URI uri ? uri : URI.create(HeaderUtil.asString(value));
	}

	public static Map<String, NewCookie> newCookies(MultivaluedMap<String, ?> headers) {
		Map<String, NewCookie> result = new HashMap<>();
		List<?> values = headers.get(HttpHeaders.SET_COOKIE);
		if (values != null) {
			for (Object value : values) {
				NewCookie cookie;
				if (value instanceof NewCookie c) {
					cookie = c;
				} else {
					try {
						cookie = HeaderDelegates.parseNewCookie(HeaderUtil.asString(value));
					} catch (IllegalArgumentException e) {
						// one header which is not a cookie must not hide the cookies of the others
						continue;
					}
				}
				result.put(cookie.getName(), cookie);
			}
		}
		return result;
	}

	public static Map<String, Cookie> cookies(MultivaluedMap<String, ?> headers) {
		Map<String, Cookie> result = new HashMap<>();
		List<?> values = headers.get(HttpHeaders.COOKIE);
		if (values != null) {
			for (Object value : values) {
				if (value instanceof Cookie cookie) {
					result.put(cookie.getName(), cookie);
				} else {
					HeaderDelegates.parseCookies(HeaderUtil.asString(value)).forEach(c -> result.putIfAbsent(c.getName(), c));
				}
			}
		}
		return result;
	}

	public static Set<Link> links(MultivaluedMap<String, ?> headers) {
		Set<Link> result = new LinkedHashSet<>();
		List<?> values = headers.get(HttpHeaders.LINK);
		if (values != null) {
			for (Object value : values) {
				if (value instanceof Link link) {
					result.add(link);
				} else {
					for (String link : HeaderUtil.splitLinks(HeaderUtil.asString(value))) {
						try {
							result.add(LinkImpl.parse(link));
						} catch (IllegalArgumentException e) {
							// one element which is not a link must not hide the other links
						}
					}
				}
			}
		}
		return result;
	}

	public static Link link(MultivaluedMap<String, ?> headers, String relation) {
		for (Link link : links(headers)) {
			if (link.getRels().contains(relation)) {
				return link;
			}
		}
		return null;
	}

	public static List<MediaType> acceptableMediaTypes(MultivaluedMap<String, ?> headers) {
		return MediaTypes.parseAccept(string(headers, HttpHeaders.ACCEPT));
	}

	public static List<Locale> acceptableLanguages(MultivaluedMap<String, ?> headers) {
		String value = string(headers, HttpHeaders.ACCEPT_LANGUAGE);
		if (value == null || value.isBlank()) {
			return List.of(Locale.of("*"));
		}
		return weighted(value).stream().map(w -> "*".equals(w.value()) ? Locale.of("*") : Locale.forLanguageTag(w.value()))
				.toList();
	}

	/** An element of an Accept-* header. */
	public record Weighted(String value, double quality) {
	}

	/** Splits an Accept-* header, most preferred value first. Values with quality 0 are at the end. */
	public static List<Weighted> weighted(String header) {
		List<Weighted> result = new ArrayList<>();
		for (String element : HeaderUtil.split(header, ',')) {
			List<String> parts = HeaderUtil.split(element, ';');
			if (parts.isEmpty()) {
				continue;
			}
			String quality = null;
			// the weight can follow other parameters, and its name is not case-sensitive
			for (String parameter : parts.subList(1, parts.size())) {
				int eq = parameter.indexOf('=');
				if (eq > 0 && parameter.substring(0, eq).trim().equalsIgnoreCase("q")) {
					quality = parameter.substring(eq + 1).trim();
				}
			}
			result.add(new Weighted(parts.get(0), MediaTypes.quality(quality)));
		}
		result.sort((a, b) -> Double.compare(b.quality(), a.quality()));
		return result;
	}
}
