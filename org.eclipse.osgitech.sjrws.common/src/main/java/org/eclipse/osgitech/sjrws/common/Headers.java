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

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import jakarta.ws.rs.core.AbstractMultivaluedMap;
import jakarta.ws.rs.core.MultivaluedMap;

/** Multivalued map with case-insensitive keys. */
public final class Headers<V> extends AbstractMultivaluedMap<String, V> {

	private static final Comparator<String> ORDER = Comparator.nullsFirst(String.CASE_INSENSITIVE_ORDER);

	public Headers() {
		super(new TreeMap<>(ORDER));
	}

	public static Headers<String> copyOf(Map<String, List<String>> source) {
		Headers<String> headers = new Headers<>();
		source.forEach((name, values) -> {
			if (name != null && values != null) {
				headers.addAll(name, values);
			}
		});
		return headers;
	}

	public static MultivaluedMap<String, String> toStrings(MultivaluedMap<String, ?> source) {
		Headers<String> headers = new Headers<>();
		source.forEach((name, values) -> {
			for (Object value : values) {
				headers.add(name, HeaderUtil.asString(value));
			}
		});
		return headers;
	}
}
