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
import java.time.DateTimeException;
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
	/** The obsolete formats of RFC 9110, 5.6.7. The name of the day is checked by none of them. */
	private static final DateTimeFormatter RFC_850 = DateTimeFormatter.ofPattern("dd-MMM-yy HH:mm:ss 'GMT'", Locale.ENGLISH);
	private static final DateTimeFormatter ASCTIME = DateTimeFormatter.ofPattern("MMM d HH:mm:ss yyyy", Locale.ENGLISH);
	/** The dates which the format of HTTP can express, others are written as the nearest of them. */
	private static final long FIRST_DATE = LocalDateTime.of(1, 1, 1, 0, 0).toInstant(ZoneOffset.UTC).toEpochMilli();
	private static final long LAST_DATE = LocalDateTime.of(9999, 12, 31, 23, 59, 59).toInstant(ZoneOffset.UTC).toEpochMilli();
	private static final String[] MONTHS = { "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec" };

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
		try {
			return Date.from(ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
		} catch (DateTimeParseException e) {
			// try the next of the formats of RFC 9110, 5.6.7
		}
		int day = v.indexOf(' ');
		try {
			int comma = v.indexOf(", ");
			if (comma > 0) {
				LocalDateTime date = LocalDateTime.parse(v.substring(comma + 2), RFC_850);
				// two digits are the most recent year which is not more than 50 years in the future
				if (date.isAfter(LocalDateTime.now(ZoneOffset.UTC).plusYears(50))) {
					date = date.minusYears(100);
				}
				return Date.from(date.toInstant(ZoneOffset.UTC));
			} else if (day > 0) {
				// the day of asctime is padded with a space
				return Date.from(LocalDateTime.parse(v.substring(day + 1).replace("  ", " "), ASCTIME).toInstant(ZoneOffset.UTC));
			}
		} catch (DateTimeParseException e) {
			// reported below
		}
		throw new IllegalArgumentException("Not a valid HTTP date");
	}

	public static String formatDate(Date date) {
		long time = Math.max(FIRST_DATE, Math.min(LAST_DATE, date.getTime()));
		return HTTP_DATE.format(Instant.ofEpochMilli(time).atOffset(ZoneOffset.UTC));
	}

	/**
	 * The lenient algorithm of RFC 6265, 5.1.1, because servers write the Expires attribute in many forms.
	 *
	 * @return {@code null} if it is no date, the attribute is ignored then
	 */
	static Date parseCookieDate(String value) {
		int hour = -1;
		int minute = -1;
		int second = -1;
		int day = -1;
		int month = -1;
		int year = -1;
		int length = value.length();
		for (int i = 0; i < length;) {
			while (i < length && cookieDateDelimiter(value.charAt(i))) {
				i++;
			}
			int start = i;
			while (i < length && !cookieDateDelimiter(value.charAt(i))) {
				i++;
			}
			if (start == i) {
				break;
			}
			String token = value.substring(start, i);
			int digits = 0;
			while (digits < token.length() && digit(token.charAt(digits))) {
				digits++;
			}
			int[] time = hour < 0 ? cookieTime(token) : null;
			if (time != null) {
				hour = time[0];
				minute = time[1];
				second = time[2];
			} else if (day < 0 && (digits == 1 || digits == 2)) {
				day = Integer.parseInt(token, 0, digits, 10);
			} else if (month < 0 && token.length() >= 3 && month(token) >= 0) {
				month = month(token);
			} else if (year < 0 && digits >= 2 && digits <= 4) {
				year = Integer.parseInt(token, 0, digits, 10);
				year += year >= 70 && year <= 99 ? 1900 : year <= 69 ? 2000 : 0;
			}
		}
		if (hour < 0 || hour > 23 || minute > 59 || second > 59 || day < 1 || day > 31 || month < 0 || year < 1601) {
			return null;
		}
		try {
			return Date.from(LocalDateTime.of(year, month + 1, day, hour, minute, second).toInstant(ZoneOffset.UTC));
		} catch (DateTimeException e) {
			// 31 February
			return null;
		}
	}

	private static boolean cookieDateDelimiter(char c) {
		return c == '\t' || c >= 0x20 && c <= 0x2f || c >= 0x3b && c <= 0x40 || c >= 0x5b && c <= 0x60 || c >= 0x7b && c <= 0x7e;
	}

	/** @return hour, minute and second of a token such as 8:49:37, or {@code null} */
	private static int[] cookieTime(String token) {
		int[] time = new int[3];
		int position = 0;
		for (int field = 0; field < 3; field++) {
			int start = position;
			while (position < token.length() && position - start < 2 && digit(token.charAt(position))) {
				time[field] = time[field] * 10 + token.charAt(position++) - '0';
			}
			if (position == start || field < 2 && (position == token.length() || token.charAt(position++) != ':')) {
				return null;
			}
		}
		// more digits are no time, other characters after it are ignored
		return position < token.length() && digit(token.charAt(position)) ? null : time;
	}

	private static boolean digit(char c) {
		return c >= '0' && c <= '9';
	}

	private static int month(String token) {
		for (int i = 0; i < MONTHS.length; i++) {
			if (token.regionMatches(true, 0, MONTHS[i], 0, 3)) {
				return i;
			}
		}
		return -1;
	}

	/** RFC 9110, 8.8.3: always quoted, the prefix of a weak one is case-sensitive, and nothing is escaped. */
	private static EntityTag parseTag(String value) {
		String v = value.trim();
		boolean weak = v.startsWith("W/");
		if (weak) {
			v = v.substring(2);
		}
		if (v.length() < 2 || v.charAt(0) != '"' || v.indexOf('"', 1) != v.length() - 1) {
			throw new IllegalArgumentException("Not a valid entity tag");
		}
		return new EntityTag(v.substring(1, v.length() - 1), weak);
	}

	private static String formatTag(EntityTag tag) {
		String value = tag.getValue();
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c == '"' || c < 0x21 && c != ' ' || c == 0x7f) {
				throw new IllegalArgumentException("The entity tag contains a double quote or a control character, which"
						+ " cannot be written (RFC 9110, 8.8.3). The header is not written, because a recipient would read"
						+ " another tag. Use a value without these characters, for example a hash as hexadecimal digits.");
			}
		}
		return (tag.isWeak() ? "W/\"" : "\"") + value + '"';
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

	/**
	 * Parses the value of a Cookie request header, RFC 6265 plus the $-attributes of RFC 2965. Only the semicolon separates
	 * cookies as in RFC 6265, a comma is part of the value.
	 */
	public static List<Cookie> parseCookies(String header) {
		List<Cookie> result = new ArrayList<>(2);
		int version = 0;
		Cookie.Builder builder = null;
		for (String pair : HeaderUtil.splitCookie(header)) {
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
		StringBuilder sb = new StringBuilder(32).append(cookieName(cookie.getName())).append('=');
		if (cookie.getValue() != null) {
			sb.append(cookieValue(cookie.getValue()));
		}
		attribute(sb, "$Path", cookie.getPath());
		attribute(sb, "$Domain", cookie.getDomain());
		return sb.toString();
	}

	/**
	 * Parses a Set-Cookie header as RFC 6265, 5.2 demands: an attribute which is unknown or has no valid value is ignored and
	 * does not make the cookie invalid.
	 */
	static NewCookie parseNewCookie(String value) {
		List<String> parts = HeaderUtil.splitCookie(value);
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
			case "max-age" -> {
				Integer seconds = number(argument);
				if (seconds != null) {
					builder.maxAge(seconds);
				}
			}
			case "version" -> {
				Integer version = number(argument);
				if (version != null) {
					builder.version(version);
				}
			}
			case "expires" -> builder.expiry(parseCookieDate(argument));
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

	/** @return {@code null} if it is no number of the range */
	private static Integer number(String value) {
		try {
			return Integer.valueOf(value);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static String formatNewCookie(NewCookie cookie) {
		StringBuilder sb = new StringBuilder(64).append(cookieName(cookie.getName())).append('=');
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

	/*
	 * Nothing of a cookie is quoted or escaped when it is written: a recipient ends a value at the first semicolon whether it
	 * is quoted or not (RFC 6265, 5.2), so that a value from outside could add attributes such as Domain. Characters which
	 * the grammar of RFC 6265, 4.1.1 does not allow are rejected instead.
	 */

	private static String cookieName(String name) {
		if (!HeaderUtil.isToken(name)) {
			throw illegalCookie("name", "letters, digits and !#$%&'*+-.^_`|~");
		}
		return name;
	}

	/** @param value cookie-octets, which can be enclosed in double quotes */
	private static String cookieValue(String value) {
		int length = value.length();
		boolean quoted = length >= 2 && value.charAt(0) == '"' && value.charAt(length - 1) == '"';
		for (int i = quoted ? 1 : 0; i < (quoted ? length - 1 : length); i++) {
			char c = value.charAt(i);
			if (c <= ' ' || c >= 0x7f || c == '"' || c == ',' || c == ';' || c == '\\') {
				throw illegalCookie("value", "visible ASCII characters without double quote, comma, semicolon and backslash");
			}
		}
		return value;
	}

	private static void attribute(StringBuilder sb, String name, String value) {
		if (value != null) {
			for (int i = 0; i < value.length(); i++) {
				char c = value.charAt(i);
				if (c < ' ' || c >= 0x7f || c == ';') {
					throw illegalCookie("attribute " + name, "ASCII characters without semicolon and control characters");
				}
			}
			sb.append(';').append(name).append('=').append(value);
		}
	}

	private static IllegalArgumentException illegalCookie(String part, String allowed) {
		return new IllegalArgumentException("The " + part + " of a cookie contains a character which is not allowed there, only "
				+ allowed + " (RFC 6265, 4.1.1). The header is not written, because such a character could add attributes"
				+ " or another cookie. Encode the text first, for example as Base64 without padding or with percent-encoding.");
	}
}
