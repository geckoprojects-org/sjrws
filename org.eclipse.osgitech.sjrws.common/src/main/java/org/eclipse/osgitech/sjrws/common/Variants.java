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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

import org.eclipse.osgitech.sjrws.common.MessageHeaders.Weighted;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Variant;
import jakarta.ws.rs.core.Variant.VariantListBuilder;

/** Building and server-driven selection of representation variants. */
public final class Variants {

	private Variants() {
	}

	/** The Vary header for the dimensions in which the variants differ from "not given". */
	public static String vary(List<Variant> variants) {
		StringJoiner vary = new StringJoiner(",");
		if (variants.stream().anyMatch(v -> v.getMediaType() != null)) {
			vary.add(HttpHeaders.ACCEPT);
		}
		if (variants.stream().anyMatch(v -> v.getLanguage() != null)) {
			vary.add(HttpHeaders.ACCEPT_LANGUAGE);
		}
		if (variants.stream().anyMatch(v -> v.getEncoding() != null)) {
			vary.add(HttpHeaders.ACCEPT_ENCODING);
		}
		return vary.toString();
	}

	/** @return the best variant or {@code null} if none is acceptable */
	public static Variant select(List<Variant> variants, MultivaluedMap<String, String> headers) {
		String languages = MessageHeaders.string(headers, HttpHeaders.ACCEPT_LANGUAGE);
		String encodings = MessageHeaders.string(headers, HttpHeaders.ACCEPT_ENCODING);
		List<MediaType> types = MessageHeaders.acceptableMediaTypes(headers);
		List<Weighted> acceptedLanguages = languages == null ? null : MessageHeaders.weighted(languages);
		List<Weighted> acceptedEncodings = encodings == null ? null : MessageHeaders.weighted(encodings);
		Variant best = null;
		double[] bestScore = { 0, 0, 0, 0 };
		for (Variant variant : variants) {
			double[] type = typeQuality(types, variant.getMediaType());
			double[] score = { type[0], languageQuality(acceptedLanguages, variant.getLanguage()),
					encodingQuality(acceptedEncodings, variant.getEncoding()), type[1] };
			if (score[0] > 0 && score[1] > 0 && score[2] > 0 && (best == null || Arrays.compare(score, bestScore) > 0)) {
				best = variant;
				bestScore = score;
			}
		}
		return best;
	}

	private static double[] typeQuality(List<MediaType> accepted, MediaType type) {
		if (type == null) {
			return new double[] { 1, 0 };
		}
		int specificity = -1;
		double quality = 0;
		for (MediaType candidate : accepted) {
			if (MediaTypes.compatible(candidate, type) && MediaTypes.specificity(candidate) > specificity) {
				specificity = MediaTypes.specificity(candidate);
				quality = MediaTypes.quality(candidate, "q");
			}
		}
		return new double[] { quality * MediaTypes.quality(type, "qs"), specificity };
	}

	private static double languageQuality(List<Weighted> accepted, Locale language) {
		if (accepted == null || language == null) {
			return 1;
		}
		String tag = language.toLanguageTag().toLowerCase(Locale.ROOT);
		// the longest range which matches decides (RFC 4647, 3.3.1), so that "en-gb;q=0, en" excludes British English
		double quality = 0;
		int length = -1;
		for (Weighted candidate : accepted) {
			String range = candidate.value().toLowerCase(Locale.ROOT);
			boolean matches = "*".equals(range) ? length < 0 : tag.equals(range) || tag.startsWith(range + '-');
			if (matches && range.length() > length) {
				quality = candidate.quality();
				length = "*".equals(range) ? 0 : range.length();
			}
		}
		return quality;
	}

	private static double encodingQuality(List<Weighted> accepted, String encoding) {
		if (accepted == null || encoding == null) {
			return 1;
		}
		double wildcard = "identity".equalsIgnoreCase(encoding) ? 0.001 : 0;
		for (Weighted candidate : accepted) {
			if (candidate.value().equalsIgnoreCase(encoding)) {
				return candidate.quality();
			}
			if ("*".equals(candidate.value())) {
				wildcard = candidate.quality();
			}
		}
		return wildcard;
	}

	static final class ListBuilder extends VariantListBuilder {

		private final List<Variant> variants = new ArrayList<>();
		private final List<MediaType> types = new ArrayList<>();
		private final List<Locale> languages = new ArrayList<>();
		private final List<String> encodings = new ArrayList<>();

		@Override
		public List<Variant> build() {
			if (!types.isEmpty() || !languages.isEmpty() || !encodings.isEmpty()) {
				add();
			}
			List<Variant> result = new ArrayList<>(variants);
			variants.clear();
			return result;
		}

		@Override
		public VariantListBuilder add() {
			if (types.isEmpty() && languages.isEmpty() && encodings.isEmpty()) {
				throw new IllegalStateException("There is no media type, language or encoding for the variant");
			}
			for (MediaType type : orNull(types)) {
				for (Locale language : orNull(languages)) {
					for (String encoding : orNull(encodings)) {
						variants.add(new Variant(type, language, encoding));
					}
				}
			}
			types.clear();
			languages.clear();
			encodings.clear();
			return this;
		}

		private static <T> List<T> orNull(List<T> values) {
			return values.isEmpty() ? Arrays.asList((T) null) : values;
		}

		@Override
		public VariantListBuilder languages(Locale... values) {
			languages.addAll(Arrays.asList(values));
			return this;
		}

		@Override
		public VariantListBuilder encodings(String... values) {
			encodings.addAll(Arrays.asList(values));
			return this;
		}

		@Override
		public VariantListBuilder mediaTypes(MediaType... values) {
			types.addAll(Arrays.asList(values));
			return this;
		}
	}
}
