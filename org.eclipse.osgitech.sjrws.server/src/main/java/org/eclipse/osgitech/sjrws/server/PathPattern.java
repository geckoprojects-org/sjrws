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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.osgitech.sjrws.common.UriUtil;
import org.eclipse.osgitech.sjrws.common.UriUtil.Component;

/** A path template as a regular expression, see chapter 3.7.3 of the specification. */
public final class PathPattern implements Comparable<PathPattern> {

	private static final String DEFAULT_REGEX = "[^/]+?";

	private final String template;
	private final Pattern pattern;
	private final String regex;
	private final List<String> names = new ArrayList<>(2);
	private final List<Integer> groups = new ArrayList<>(2);
	private final int tailGroup;
	private int literals;
	private int customRegexes;
	/** The literal text with which every matching path starts, "" if the template starts with a variable. */
	private String start = "";

	/** @param prefix whether the rest of the path can follow, as for resource classes and locators */
	PathPattern(String path, boolean prefix) {
		String trimmed = path == null ? "" : path;
		if (trimmed.startsWith("/")) {
			trimmed = trimmed.substring(1);
		}
		if (trimmed.endsWith("/")) {
			trimmed = trimmed.substring(0, trimmed.length() - 1);
		}
		template = trimmed;
		StringBuilder sb = new StringBuilder();
		int group = 1;
		int position = 0;
		while (position < trimmed.length()) {
			int open = trimmed.indexOf('{', position);
			literal(sb, trimmed.substring(position, open < 0 ? trimmed.length() : open), position == 0);
			if (open < 0) {
				break;
			}
			int close = closingBrace(trimmed, open);
			if (close < 0) {
				throw new IllegalArgumentException("Missing } in path template " + path);
			}
			String variable = trimmed.substring(open + 1, close);
			int colon = variable.indexOf(':');
			String name = (colon < 0 ? variable : variable.substring(0, colon)).trim();
			String expression = colon < 0 ? DEFAULT_REGEX : variable.substring(colon + 1).trim();
			if (name.isEmpty() || expression.isEmpty()) {
				throw new IllegalArgumentException("Not a valid path template " + path);
			}
			if (colon >= 0) {
				customRegexes++;
			}
			names.add(name);
			groups.add(group);
			// expressions of the application can contain groups themselves
			group += 1 + Pattern.compile(expression).matcher("").groupCount();
			sb.append('(').append(expression).append(')');
			position = close + 1;
		}
		regex = sb.toString();
		pattern = Pattern.compile((sb.isEmpty() ? "" : "/" + sb) + (prefix ? "(/.*)?" : "(/)?"));
		tailGroup = group;
	}

	private static int closingBrace(String text, int open) {
		int depth = 0;
		for (int i = open; i < text.length(); i++) {
			char c = text.charAt(i);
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

	private void literal(StringBuilder sb, String text, boolean first) {
		if (!text.isEmpty()) {
			String encoded = UriUtil.canonicalLiteral(UriUtil.encode(text, Component.PATH, true, false));
			literals += encoded.length();
			sb.append(Pattern.quote(encoded));
			if (first) {
				start = '/' + encoded;
			}
		}
	}

	/**
	 * Whether the path can match at all. Most paths of an application start with other text than a given
	 * request, which is found out much faster this way than by the regular expression.
	 */
	boolean canMatch(String path) {
		return path.startsWith(start);
	}

	Matcher matcher(CharSequence path) {
		return pattern.matcher(path);
	}

	/** The part of the path which follows the match, "" if there is none. */
	String tail(Matcher matcher) {
		String tail = matcher.group(tailGroup);
		return tail == null ? "" : tail;
	}

	int tailStart(Matcher matcher) {
		int start = matcher.start(tailGroup);
		return start < 0 ? matcher.end() : start;
	}

	List<String> names() {
		return names;
	}

	int group(int index) {
		return groups.get(index);
	}

	/** The template without leading and trailing slash. */
	public String template() {
		return template;
	}

	/** Two templates which only differ in the names of their variables are the same. */
	boolean sameAs(PathPattern other) {
		return regex.equals(other.regex);
	}

	/** The most specific pattern comes first. */
	@Override
	public int compareTo(PathPattern other) {
		int result = Integer.compare(other.literals, literals);
		if (result == 0) {
			result = Integer.compare(other.names.size(), names.size());
		}
		return result == 0 ? Integer.compare(other.customRegexes, customRegexes) : result;
	}

	@Override
	public String toString() {
		return '/' + template;
	}
}
