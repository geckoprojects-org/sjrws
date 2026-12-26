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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.ext.RuntimeDelegate.HeaderDelegate;

/** The header delegates required by {@code RuntimeDelegate.createHeaderDelegate}. */
@SuppressWarnings("deprecation")
public final class HeaderDelegates {

	private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter
			.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.ENGLISH);

	private record Delegate<T>(Function<String, T> reader, Function<T, String> writer) implements HeaderDelegate<T> {

		@Override
		public T fromString(String value) {
			if (value == null) {
				throw new IllegalArgumentException("Header value is null");
			}
			return reader.apply(value);
		}

		@Override
		public String toString(T value) {
			if (value == null) {
				throw new IllegalArgumentException("Header value is null");
			}
			return writer.apply(value);
		}
	}

	private static final HeaderDelegate<MediaType> MEDIA_TYPE = new Delegate<>(MediaTypes::parse, MediaTypes::toString);
	private static final HeaderDelegate<EntityTag> ENTITY_TAG = new Delegate<>(HeaderDelegates::parseTag,
			HeaderDelegates::formatTag);
	private static final HeaderDelegate<CacheControl> CACHE_CONTROL = new Delegate<>(HeaderDelegates::parseCacheControl,
			HeaderDelegates::formatCacheControl);
	private static final HeaderDelegate<NewCookie> NEW_COOKIE = new Delegate<>(HeaderDelegates::parseNewCookie,
			HeaderDelegates::formatNewCookie);
	private static final HeaderDelegate<Cookie> COOKIE = new Delegate<>(HeaderDelegates::parseCookie,
			HeaderDelegates::formatCookie);
	private static final HeaderDelegate<Link> LINK = new Delegate<>(LinkImpl::parse, LinkImpl::format);
	private static final HeaderDelegate<Date> DATE = new Delegate<>(HeaderDelegates::parseDate,
			HeaderDelegates::formatDate);
	private static final HeaderDelegate<Locale> LOCALE = new Delegate<>(Locale::forLanguageTag, Locale::toLanguageTag);
	private static final HeaderDelegate<URI> URI_DELEGATE = new Delegate<>(URI::create, URI::toASCIIString);

	private HeaderDelegates() {
	}

	/** @return the delegate or {@code null} if the type has none */
	public static HeaderDelegate<?> find(Class<?> type) {
		if (MediaType.class.isAssignableFrom(type)) {
			return MEDIA_TYPE;
		} else if (NewCookie.class.isAssignableFrom(type)) {
			return NEW_COOKIE;
		} else if (Cookie.class.isAssignableFrom(type)) {
			return COOKIE;
		} else if (EntityTag.class.isAssignableFrom(type)) {
			return ENTITY_TAG;
		} else if (CacheControl.class.isAssignableFrom(type)) {
			return CACHE_CONTROL;
		} else if (Link.class.isAssignableFrom(type)) {
			return LINK;
		} else if (Date.class.isAssignableFrom(type)) {
			return DATE;
		} else if (Locale.class == type) {
			return LOCALE;
		} else if (URI.class == type) {
			return URI_DELEGATE;
		}
		return null;
	}

	public static Date parseDate(String value) {
		String v = value.trim();
		for (DateTimeFormatter format : List.of(DateTimeFormatter.RFC_1123_DATE_TIME,
				DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss zzz", Locale.ENGLISH))) {
			try {
				return Date.from(ZonedDateTime.parse(v, format).toInstant());
			} catch (DateTimeParseException e) {
				// try the next of the formats of RFC 9110, 5.6.7
			}
		}
		try {
			return Date.from(LocalDateTime
					.parse(v.replaceAll(" +", " "), DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.ENGLISH))
					.toInstant(ZoneOffset.UTC));
		} catch (DateTimeParseException e) {
			throw new IllegalArgumentException("Not a valid HTTP date", e);
		}
	}

	public static String formatDate(Date date) {
		return HTTP_DATE.format(Instant.ofEpochMilli(date.getTime()).atOffset(ZoneOffset.UTC));
	}

	private static EntityTag parseTag(String value) {
		String v = value.trim();
		boolean weak = v.startsWith("W/");
		if (weak) {
			v = v.substring(2);
		}
		return new EntityTag(HeaderUtil.unquote(v), weak);
	}

	private static String formatTag(EntityTag tag) {
		return (tag.isWeak() ? "W/" : "") + HeaderUtil.quote(tag.getValue());
	}

	private static CacheControl parseCacheControl(String value) {
		CacheControl cc = new CacheControl();
		cc.setNoTransform(false);
		for (String directive : HeaderUtil.split(value, ',')) {
			int eq = directive.indexOf('=');
			String name = (eq < 0 ? directive : directive.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
			String argument = eq < 0 ? null : HeaderUtil.unquote(directive.substring(eq + 1));
			switch (name) {
			case "private" -> {
				cc.setPrivate(true);
				if (argument != null) {
					cc.getPrivateFields().addAll(HeaderUtil.split(argument, ','));
				}
			}
			case "no-cache" -> {
				cc.setNoCache(true);
				if (argument != null) {
					cc.getNoCacheFields().addAll(HeaderUtil.split(argument, ','));
				}
			}
			case "no-store" -> cc.setNoStore(true);
			case "no-transform" -> cc.setNoTransform(true);
			case "must-revalidate" -> cc.setMustRevalidate(true);
			case "proxy-revalidate" -> cc.setProxyRevalidate(true);
			case "max-age" -> cc.setMaxAge(seconds(argument));
			case "s-maxage" -> cc.setSMaxAge(seconds(argument));
			default -> cc.getCacheExtension().put(name, argument);
			}
		}
		return cc;
	}

	private static int seconds(String value) {
		try {
			return Integer.parseInt(String.valueOf(value));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("Not a valid number of seconds", e);
		}
	}

	private static String formatCacheControl(CacheControl cc) {
		StringBuilder sb = new StringBuilder();
		if (cc.isPrivate()) {
			directive(sb, "private", cc.getPrivateFields().isEmpty() ? null : HeaderUtil.quote(String.join(", ", cc.getPrivateFields())));
		}
		if (cc.isNoCache()) {
			directive(sb, "no-cache", cc.getNoCacheFields().isEmpty() ? null : HeaderUtil.quote(String.join(", ", cc.getNoCacheFields())));
		}
		if (cc.isNoStore()) {
			directive(sb, "no-store", null);
		}
		if (cc.isNoTransform()) {
			directive(sb, "no-transform", null);
		}
		if (cc.isMustRevalidate()) {
			directive(sb, "must-revalidate", null);
		}
		if (cc.isProxyRevalidate()) {
			directive(sb, "proxy-revalidate", null);
		}
		if (cc.getMaxAge() != -1) {
			directive(sb, "max-age", String.valueOf(cc.getMaxAge()));
		}
		if (cc.getSMaxAge() != -1) {
			directive(sb, "s-maxage", String.valueOf(cc.getSMaxAge()));
		}
		cc.getCacheExtension().forEach((n, v) -> directive(sb, n, v == null ? null : HeaderUtil.quoteIfNeeded(v)));
		return sb.toString();
	}

	private static void directive(StringBuilder sb, String name, String value) {
		if (!sb.isEmpty()) {
			sb.append(", ");
		}
		sb.append(name);
		if (value != null) {
			sb.append('=').append(value);
		}
	}

	private static Cookie parseCookie(String value) {
		List<Cookie> cookies = parseCookies(value);
		if (cookies.isEmpty()) {
			throw new IllegalArgumentException("Not a valid cookie");
		}
		return cookies.get(0);
	}

	/** Parses the value of a Cookie request header, RFC 6265 plus the $-attributes of RFC 2965. */
	public static List<Cookie> parseCookies(String header) {
		List<Cookie> result = new ArrayList<>(2);
		int version = 0;
		Cookie.Builder builder = null;
		for (String pair : HeaderUtil.split(header.replace(',', ';'), ';')) {
			int eq = pair.indexOf('=');
			if (eq <= 0) {
				continue;
			}
			String name = pair.substring(0, eq).trim();
			String value = HeaderUtil.unquote(pair.substring(eq + 1));
			if (name.charAt(0) != '$') {
				if (builder != null) {
					result.add(builder.build());
				}
				builder = new Cookie.Builder(name);
				builder.value(value).version(version);
			} else if (name.equalsIgnoreCase("$Version")) {
				version = value.equals("1") ? 1 : 0;
			} else if (builder != null && name.equalsIgnoreCase("$Path")) {
				builder.path(value);
			} else if (builder != null && name.equalsIgnoreCase("$Domain")) {
				builder.domain(value);
			}
		}
		if (builder != null) {
			result.add(builder.build());
		}
		return result;
	}

	private static String formatCookie(Cookie cookie) {
		StringBuilder sb = new StringBuilder(32).append(cookie.getName()).append('=').append(cookie.getValue());
		attribute(sb, "$Path", cookie.getPath());
		attribute(sb, "$Domain", cookie.getDomain());
		return sb.toString();
	}

	private static NewCookie parseNewCookie(String value) {
		List<String> parts = HeaderUtil.split(value, ';');
		int eq = parts.isEmpty() ? -1 : parts.get(0).indexOf('=');
		if (eq <= 0) {
			throw new IllegalArgumentException("Not a valid cookie");
		}
		NewCookie.Builder builder = new NewCookie.Builder(parts.get(0).substring(0, eq).trim());
		builder.value(HeaderUtil.unquote(parts.get(0).substring(eq + 1)));
		for (String attribute : parts.subList(1, parts.size())) {
			int i = attribute.indexOf('=');
			String name = (i < 0 ? attribute : attribute.substring(0, i)).trim().toLowerCase(Locale.ROOT);
			String argument = i < 0 ? "" : HeaderUtil.unquote(attribute.substring(i + 1));
			switch (name) {
			case "path" -> builder.path(argument);
			case "domain" -> builder.domain(argument);
			case "comment" -> builder.comment(argument);
			case "max-age" -> builder.maxAge(seconds(argument));
			case "version" -> builder.version(seconds(argument));
			case "expires" -> builder.expiry(parseDate(argument.replace('-', ' ')));
			case "secure" -> builder.secure(true);
			case "httponly" -> builder.httpOnly(true);
			case "samesite" -> builder.sameSite(switch (argument.toLowerCase(Locale.ROOT)) {
			case "strict" -> NewCookie.SameSite.STRICT;
			case "none" -> NewCookie.SameSite.NONE;
			default -> NewCookie.SameSite.LAX;
			});
			default -> {
				// unknown attributes are ignored, RFC 6265, 5.2
			}
			}
		}
		return builder.build();
	}

	private static String formatNewCookie(NewCookie cookie) {
		StringBuilder sb = new StringBuilder(64).append(cookie.getName()).append('=');
		if (cookie.getValue() != null) {
			sb.append(cookieValue(cookie.getValue()));
		}
		sb.append(";Version=").append(cookie.getVersion());
		attribute(sb, "Comment", cookie.getComment());
		attribute(sb, "Domain", cookie.getDomain());
		attribute(sb, "Path", cookie.getPath());
		if (cookie.getMaxAge() != NewCookie.DEFAULT_MAX_AGE) {
			sb.append(";Max-Age=").append(cookie.getMaxAge());
		}
		if (cookie.getExpiry() != null) {
			sb.append(";Expires=").append(formatDate(cookie.getExpiry()));
		}
		if (cookie.getSameSite() != null) {
			sb.append(";SameSite=").append(switch (cookie.getSameSite()) {
			case STRICT -> "Strict";
			case LAX -> "Lax";
			case NONE -> "None";
			});
		}
		if (cookie.isSecure()) {
			sb.append(";Secure");
		}
		if (cookie.isHttpOnly()) {
			sb.append(";HttpOnly");
		}
		return sb.toString();
	}

	private static void attribute(StringBuilder sb, String name, String value) {
		if (value != null) {
			sb.append(';').append(name).append('=').append(cookieValue(value));
		}
	}

	/** Quotes values which would otherwise be able to add attributes to the cookie. */
	private static String cookieValue(String value) {
		return value.indexOf(';') >= 0 || value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf(' ') >= 0
				? HeaderUtil.quote(value)
				: value;
	}
}
