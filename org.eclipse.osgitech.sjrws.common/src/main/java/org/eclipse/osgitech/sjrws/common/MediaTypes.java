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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.ws.rs.core.MediaType;

/** Parsing, matching and ordering of media types. */
public final class MediaTypes {

	public static final List<MediaType> ANY = List.of(MediaType.WILDCARD_TYPE);

	private MediaTypes() {
	}

	public static MediaType parse(String value) {
		if (value == null) {
			throw new IllegalArgumentException("Media type is null");
		}
		List<String> parts = HeaderUtil.split(value, ';');
		if (parts.isEmpty()) {
			throw new IllegalArgumentException("Media type is empty");
		}
		String full = parts.get(0);
		int slash = full.indexOf('/');
		String type = slash < 0 ? full : full.substring(0, slash).trim();
		String subtype = slash < 0 ? MediaType.MEDIA_TYPE_WILDCARD : full.substring(slash + 1).trim();
		if (!HeaderUtil.isToken(type) || !HeaderUtil.isToken(subtype) || slash < 0 && !"*".equals(type)) {
			throw new IllegalArgumentException("Not a valid media type");
		}
		if (parts.size() == 1) {
			return new MediaType(type, subtype);
		}
		Map<String, String> parameters = new LinkedHashMap<>();
		for (String parameter : parts.subList(1, parts.size())) {
			int eq = parameter.indexOf('=');
			if (eq > 0) {
				parameters.put(parameter.substring(0, eq).trim().toLowerCase(Locale.ROOT),
						HeaderUtil.unquote(parameter.substring(eq + 1)));
			}
		}
		return new MediaType(type, subtype, parameters);
	}

	public static String toString(MediaType type) {
		if (type.getParameters().isEmpty()) {
			return type.getType() + '/' + type.getSubtype();
		}
		StringBuilder sb = new StringBuilder(48).append(type.getType()).append('/').append(type.getSubtype());
		type.getParameters()
				.forEach((name, value) -> sb.append(';').append(name).append('=').append(HeaderUtil.quoteIfNeeded(value)));
		return sb.toString();
	}

	public static List<MediaType> parseAll(String... values) {
		List<MediaType> result = new ArrayList<>(values.length);
		for (String value : values) {
			for (String single : HeaderUtil.split(value, ',')) {
				result.add(parse(single));
			}
		}
		return List.copyOf(result);
	}

	/** Parses an Accept header, most preferred type first. */
	public static List<MediaType> parseAccept(String header) {
		if (header == null || header.isBlank()) {
			return ANY;
		}
		List<MediaType> result = new ArrayList<>(parseAll(header));
		result.sort(Comparator.comparingDouble((MediaType m) -> quality(m, "q")).reversed()
				.thenComparing(Comparator.comparingInt(MediaTypes::specificity).reversed()));
		return result;
	}

	public static double quality(MediaType type, String parameter) {
		return quality(type.getParameters().get(parameter));
	}

	/**
	 * @param value a weight of RFC 9110, 12.4.2: 0 to 1 with a decimal point. Everything else which Java takes for a number,
	 *            such as NaN, hexadecimal digits or exponents, is not one.
	 */
	public static double quality(String value) {
		if (value == null) {
			return 1.0;
		}
		int length = value.length();
		boolean valid = length > 0 && length <= 16 && (value.charAt(0) == '0' || value.charAt(0) == '1')
				&& (length == 1 || value.charAt(1) == '.');
		for (int i = 2; valid && i < length; i++) {
			valid = value.charAt(i) >= '0' && value.charAt(i) <= '9';
		}
		double q = valid ? Double.parseDouble(value) : 2;
		if (q > 1) {
			throw new IllegalArgumentException("Not a valid quality value");
		}
		return q;
	}

	/** 2 for n/m, 1 for n/*, 0 for *&#47;*. A structured wildcard such as *+xml counts as n/*. */
	public static int specificity(MediaType type) {
		if (type.isWildcardType()) {
			return 0;
		}
		return type.isWildcardSubtype() || type.getSubtype().startsWith("*+") ? 1 : 2;
	}

	/** Like {@link MediaType#isCompatible(MediaType)}, but also knows structured suffixes (application/*+xml). */
	public static boolean compatible(MediaType a, MediaType b) {
		return a.isCompatible(b) || suffixMatch(a, b) || suffixMatch(b, a);
	}

	private static boolean suffixMatch(MediaType pattern, MediaType type) {
		return pattern.getSubtype().startsWith("*+") && pattern.getType().equalsIgnoreCase(type.getType())
				&& type.getSubtype().toLowerCase(Locale.ROOT).endsWith(pattern.getSubtype().substring(1));
	}

	/** Best specificity with which one of the declared types supports the given one, -1 if none does. */
	public static int bestMatch(List<MediaType> declared, MediaType type) {
		int best = -1;
		for (MediaType candidate : declared) {
			if (compatible(candidate, type)) {
				best = Math.max(best, specificity(candidate));
			}
		}
		return best;
	}

	/** The type without the negotiation parameters q and qs. */
	public static MediaType stripQuality(MediaType type) {
		if (!type.getParameters().containsKey("q") && !type.getParameters().containsKey("qs")) {
			return type;
		}
		Map<String, String> parameters = new LinkedHashMap<>(type.getParameters());
		parameters.remove("q");
		parameters.remove("qs");
		return new MediaType(type.getType(), type.getSubtype(), parameters);
	}
}
