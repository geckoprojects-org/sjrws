/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.common;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;

/** Percent encoding, normalization and resolution of URIs, RFC 3986. */
public final class UriUtil {

	/** More than any form which somebody fills in, and little memory: about 150 KB. */
	static final int MAX_FORM_PARAMETERS = 1000;

	/** The parts of a URI, which differ in the characters allowed unencoded. */
	public enum Component {
		SCHEME(""), USER_INFO("!$&'()*+,;=:"), HOST("!$&'()*+,;=:[]"), PATH("!$&'()*+,;=:@/"), PATH_SEGMENT("!$&'()*+,;=:@"),
		MATRIX("!$&'()*+,:@"), QUERY("!$&'()*+,;=:@/?"), QUERY_PARAM("!$'()*,;:@/?"), FRAGMENT("!$&'()*+,;=:@/?");

		private final BitSet allowed = new BitSet(128);

		Component(String extra) {
			for (char c = 0; c < 128; c++) {
				if (isUnreserved(c) || extra.indexOf(c) >= 0) {
					allowed.set(c);
				}
			}
		}
	}

	private static final char[] HEX = "0123456789ABCDEF".toCharArray();

	private UriUtil() {
	}

	static boolean isUnreserved(char c) {
		return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '.' || c == '_'
				|| c == '~';
	}

	/** Encodes everything which is not allowed, including the percent sign. */
	public static String encode(String value, Component component) {
		return encode(value, component, false, false);
	}

	/**
	 * @param keepEncoded leave existing percent-encoded triplets alone
	 * @param keepTemplates leave {templates} alone
	 */
	public static String encode(String value, Component component, boolean keepEncoded, boolean keepTemplates) {
		StringBuilder sb = null;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			int end = i + 1;
			boolean keep = c < 128 && component.allowed.get(c);
			if (!keep && c == '%' && keepEncoded && isTriplet(value, i)) {
				keep = true;
				end = i + 3;
			} else if (!keep && c == '{' && keepTemplates) {
				int close = closingBrace(value, i);
				if (close > 0) {
					keep = true;
					end = close + 1;
				}
			}
			if (keep) {
				if (sb != null) {
					sb.append(value, i, end);
				}
			} else {
				if (sb == null) {
					sb = new StringBuilder(value.length() + 16).append(value, 0, i);
				}
				if (Character.isHighSurrogate(c) && end < value.length()) {
					end++;
				}
				if (c == ' ' && component == Component.QUERY_PARAM) {
					sb.append('+');
				} else {
					for (byte b : value.substring(i, end).getBytes(StandardCharsets.UTF_8)) {
						sb.append('%').append(HEX[b >> 4 & 0xF]).append(HEX[b & 0xF]);
					}
				}
			}
			i = end - 1;
		}
		return sb == null ? value : sb.toString();
	}

	/** Index of the brace closing the one at the given position, -1 if there is none. */
	static int closingBrace(String value, int open) {
		int depth = 0;
		for (int i = open; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c == '\\') {
				i++;
			} else if (c == '{') {
				depth++;
			} else if (c == '}' && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	private static boolean isTriplet(String value, int i) {
		return i + 2 < value.length() && Character.digit(value.charAt(i + 1), 16) >= 0
				&& Character.digit(value.charAt(i + 2), 16) >= 0;
	}

	/**
	 * Decodes strictly: malformed triplets and invalid UTF-8 are rejected instead of being
	 * replaced, otherwise different inputs would become the same value.
	 */
	public static String decode(String value, boolean plusIsSpace) {
		if (value.indexOf('%') < 0 && (!plusIsSpace || value.indexOf('+') < 0)) {
			return value;
		}
		StringBuilder sb = new StringBuilder(value.length());
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c == '%') {
				if (!isTriplet(value, i)) {
					throw new IllegalArgumentException("Malformed percent encoding");
				}
				bytes.write(Character.digit(value.charAt(i + 1), 16) << 4 | Character.digit(value.charAt(i + 2), 16));
				i += 2;
			} else {
				flush(bytes, sb);
				sb.append(c == '+' && plusIsSpace ? ' ' : c);
			}
		}
		flush(bytes, sb);
		return sb.toString();
	}

	private static void flush(ByteArrayOutputStream bytes, StringBuilder sb) {
		if (bytes.size() > 0) {
			try {
				sb.append(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
						.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())));
			} catch (CharacterCodingException e) {
				throw new IllegalArgumentException("Percent encoding is not valid UTF-8", e);
			}
			bytes.reset();
		}
	}

	/**
	 * Normalizes a raw request path (RFC 3986, 6.2.2): unreserved characters are decoded, then
	 * dot segments are removed. The order matters, <code>%2e%2e</code> must not survive as a way
	 * around path based filters.
	 */
	public static String normalizePath(String raw) {
		String path = raw;
		if (path.indexOf('%') >= 0) {
			StringBuilder sb = new StringBuilder(path.length());
			for (int i = 0; i < path.length(); i++) {
				char c = path.charAt(i);
				if (c != '%') {
					sb.append(c);
					continue;
				}
				if (!isTriplet(path, i)) {
					throw new IllegalArgumentException("Malformed percent encoding");
				}
				int b = Character.digit(path.charAt(i + 1), 16) << 4 | Character.digit(path.charAt(i + 2), 16);
				if (b < ' ' || b == 0x7f) {
					throw new IllegalArgumentException("Control character in path");
				}
				if (b < 128 && isUnreserved((char) b)) {
					sb.append((char) b);
				} else {
					sb.append('%').append(HEX[b >> 4]).append(HEX[b & 0xF]);
				}
				i += 2;
			}
			path = sb.toString();
		}
		return path.contains("/.") ? removeDotSegments(path) : path;
	}

	/**
	 * The form of a path literal which clients usually send: characters which have no meaning in
	 * a path are not encoded.
	 */
	public static String canonicalLiteral(String encoded) {
		StringBuilder sb = new StringBuilder(encoded.length());
		for (int i = 0; i < encoded.length(); i++) {
			if (encoded.charAt(i) == '%' && isTriplet(encoded, i)) {
				char c = (char) Integer.parseInt(encoded.substring(i + 1, i + 3), 16);
				if (isUnreserved(c) || "!$&'()*+,:=@".indexOf(c) >= 0) {
					sb.append(c);
					i += 2;
					continue;
				}
			}
			sb.append(encoded.charAt(i));
		}
		return normalizePath(sb.toString());
	}

	static String removeDotSegments(String path) {
		Deque<String> out = new ArrayDeque<>();
		String[] segments = path.split("/", -1);
		for (int i = 0; i < segments.length; i++) {
			String segment = segments[i];
			boolean last = i == segments.length - 1;
			// /..;x=y/ is a parent segment for some downstream systems, treat it the same way
			int semicolon = segment.indexOf(';');
			String name = semicolon < 0 ? segment : segment.substring(0, semicolon);
			if (name.equals("..")) {
				if (out.size() > 1) {
					out.removeLast();
				}
				if (last) {
					out.addLast("");
				}
			} else if (name.equals(".")) {
				if (last) {
					out.addLast("");
				}
			} else {
				out.addLast(segment);
			}
		}
		String result = String.join("/", out);
		return path.startsWith("/") && !result.startsWith("/") ? "/" + result : result;
	}

	public static MultivaluedMap<String, String> parseQuery(String rawQuery, boolean decode) {
		return parsePairs(rawQuery, '&', decode, true);
	}

	/**
	 * A form in an entity. An entity can be much larger than a query, and a short parameter needs a multiple of its
	 * size in memory. So the number of the parameters is limited, not only the size of the entity (CWE-770).
	 *
	 * @throws IllegalArgumentException if the form has more parameters or is not valid
	 */
	public static MultivaluedMap<String, String> parseForm(String raw, boolean decode) {
		return parsePairs(raw, '&', decode, true, MAX_FORM_PARAMETERS);
	}

	public static MultivaluedMap<String, String> parsePairs(String raw, char separator, boolean decode,
			boolean plusIsSpace) {
		return parsePairs(raw, separator, decode, plusIsSpace, Integer.MAX_VALUE);
	}

	private static MultivaluedMap<String, String> parsePairs(String raw, char separator, boolean decode,
			boolean plusIsSpace, int limit) {
		MultivaluedMap<String, String> result = new MultivaluedHashMap<>();
		if (raw == null || raw.isEmpty()) {
			return result;
		}
		int start = 0;
		int count = 0;
		while (start <= raw.length()) {
			int end = raw.indexOf(separator, start);
			if (end < 0) {
				end = raw.length();
			}
			if (end > start) {
				if (++count > limit) {
					throw new IllegalArgumentException("it has more than " + limit + " parameters. Read the entity as String or "
							+ "InputStream if a form needs more");
				}
				String pair = raw.substring(start, end);
				int eq = pair.indexOf('=');
				String name = decode(eq < 0 ? pair : pair.substring(0, eq), plusIsSpace);
				String value = eq < 0 ? "" : pair.substring(eq + 1);
				result.add(name, decode ? decode(value, plusIsSpace) : value);
			}
			start = end + 1;
		}
		return result;
	}

	/** Resolves per RFC 3986. {@link URI#resolve(URI)} gets empty and query-only references wrong. */
	public static URI resolve(URI base, URI relative) {
		if (relative.isAbsolute() || base.isOpaque()) {
			return relative;
		}
		String text = relative.toString();
		if (text.isEmpty()) {
			return base;
		}
		if (text.startsWith("?") || text.startsWith("#")) {
			String b = base.toString();
			int cut = text.startsWith("?") ? b.indexOf('?') : b.indexOf('#');
			if (cut < 0) {
				cut = b.indexOf('#');
			}
			return URI.create((cut < 0 ? b : b.substring(0, cut)) + text);
		}
		URI withPath = base.getRawPath() == null || base.getRawPath().isEmpty() ? URI.create(base + "/") : base;
		return withPath.resolve(relative).normalize();
	}

	/** Relative reference from one URI to another, including ../ steps. */
	public static URI relativize(URI from, URI to) {
		if (from.isOpaque() || to.isOpaque() || !String.valueOf(from.getScheme()).equalsIgnoreCase(String.valueOf(to.getScheme()))
				|| !String.valueOf(from.getRawAuthority()).equalsIgnoreCase(String.valueOf(to.getRawAuthority()))) {
			return to;
		}
		String[] a = from.normalize().getRawPath().split("/", -1);
		String[] b = to.normalize().getRawPath().split("/", -1);
		int common = 0;
		while (common < a.length - 1 && common < b.length - 1 && a[common].equals(b[common])) {
			common++;
		}
		StringBuilder sb = new StringBuilder("../".repeat(a.length - 1 - common));
		for (int i = common; i < b.length; i++) {
			sb.append(b[i]);
			if (i < b.length - 1) {
				sb.append('/');
			}
		}
		if (to.getRawQuery() != null) {
			sb.append('?').append(to.getRawQuery());
		}
		if (to.getRawFragment() != null) {
			sb.append('#').append(to.getRawFragment());
		}
		return URI.create(sb.toString());
	}
}
