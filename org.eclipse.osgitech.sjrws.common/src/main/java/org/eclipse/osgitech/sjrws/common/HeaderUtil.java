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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import jakarta.ws.rs.ext.RuntimeDelegate;
import jakarta.ws.rs.ext.RuntimeDelegate.HeaderDelegate;

/** Quote-aware helpers for HTTP header values. */
public final class HeaderUtil {

	private HeaderUtil() {
	}

	/** Splits at the separator, ignoring separators in quoted strings and URI references. */
	public static List<String> split(String value, char separator) {
		List<String> result = new ArrayList<>(4);
		int start = 0;
		boolean quoted = false;
		boolean uri = false;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (quoted) {
				if (c == '\\') {
					i++;
				} else if (c == '"') {
					quoted = false;
				}
			} else if (c == '"') {
				quoted = true;
			} else if (c == '<') {
				uri = true;
			} else if (c == '>') {
				uri = false;
			} else if (c == separator && !uri) {
				add(result, value.substring(start, i));
				start = i + 1;
			}
		}
		add(result, value.substring(start));
		return result;
	}

	private static void add(List<String> result, String token) {
		String trimmed = token.trim();
		if (!trimmed.isEmpty()) {
			result.add(trimmed);
		}
	}

	public static String unquote(String value) {
		String v = value.trim();
		if (v.length() < 2 || v.charAt(0) != '"' || v.charAt(v.length() - 1) != '"') {
			return v;
		}
		StringBuilder sb = new StringBuilder(v.length());
		for (int i = 1; i < v.length() - 1; i++) {
			char c = v.charAt(i);
			if (c == '\\' && i + 1 < v.length() - 1) {
				c = v.charAt(++i);
			}
			sb.append(c);
		}
		return sb.toString();
	}

	public static String quote(String value) {
		return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
	}

	public static String quoteIfNeeded(String value) {
		return isToken(value) ? value : quote(value);
	}

	public static boolean isToken(String value) {
		if (value == null || value.isEmpty()) {
			return false;
		}
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			boolean ok = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
					|| "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	/** Converts a header value to its wire form using the {@link HeaderDelegate}, if there is one. */
	@SuppressWarnings("unchecked")
	public static String asString(Object value) {
		if (value == null) {
			return "";
		}
		if (value instanceof String s) {
			return s;
		}
		HeaderDelegate<Object> delegate = (HeaderDelegate<Object>) HeaderDelegates.find(value.getClass());
		if (delegate == null && !(RuntimeDelegate.getInstance() instanceof SjrwsRuntimeDelegate)) {
			// an application can replace the delegate to support its own types
			delegate = (HeaderDelegate<Object>) RuntimeDelegate.getInstance().createHeaderDelegate(value.getClass());
		}
		String result = delegate == null ? value.toString() : delegate.toString(value);
		return result == null ? "" : result;
	}

	/**
	 * Rejects control characters, so that no application value can split the response or
	 * request (CWE-113).
	 */
	public static String checked(String value) {
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < ' ' && c != '\t' || c == 0x7f) {
				throw new IllegalArgumentException("Illegal control character in header value");
			}
		}
		return value;
	}

	public static String join(Collection<?> values) {
		return join(values, ",");
	}

	public static String join(Collection<?> values, String separator) {
		if (values == null) {
			return null;
		}
		if (values.size() == 1) {
			return asString(values.iterator().next());
		}
		StringBuilder sb = new StringBuilder();
		for (Object value : values) {
			if (!sb.isEmpty()) {
				sb.append(separator);
			}
			sb.append(asString(value));
		}
		return sb.toString();
	}
}
