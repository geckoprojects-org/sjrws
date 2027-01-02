/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.spi;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads typed values from configuration properties. Numbers and lists can also be strings, as they
 * are in system properties and framework properties.
 */
public final class Settings {

	private final Map<String, ?> properties;
	private final String prefix;

	/** @param prefix is added to all names which are requested */
	public Settings(Map<String, ?> properties, String prefix) {
		this.properties = properties;
		this.prefix = prefix;
	}

	/** The value or {@code null} if it is missing or blank. */
	public String text(String name) {
		Object value = properties.get(prefix + name);
		return value == null || value.toString().isBlank() ? null : value.toString().trim();
	}

	public String text(String name, String defaultValue) {
		String value = text(name);
		return value == null ? defaultValue : value;
	}

	public boolean flag(String name, boolean defaultValue) {
		String value = text(name);
		if (value == null) {
			return defaultValue;
		}
		// a typing error must not switch off a protection
		if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) {
			throw new IllegalArgumentException(prefix + name + " is neither true nor false");
		}
		return Boolean.parseBoolean(value);
	}

	/** @throws IllegalArgumentException if the value is not a number or not in the range */
	public long number(String name, long defaultValue, long min, long max) {
		String text = text(name);
		if (text == null) {
			return defaultValue;
		}
		long value;
		try {
			value = Long.parseLong(text);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(prefix + name + " is not a number", e);
		}
		if (value < min || value > max) {
			throw new IllegalArgumentException(prefix + name + " is not in the range from " + min + " to " + max);
		}
		return value;
	}

	/** An array, a collection or a comma separated string. {@code null} if the property is missing or has no element. */
	public List<String> list(String name) {
		Object value = properties.get(prefix + name);
		Collection<?> values = switch (value) {
		case null -> null;
		case Object[] array -> Arrays.asList(array);
		case Collection<?> collection -> collection;
		default -> Arrays.asList(value.toString().split(","));
		};
		if (values == null) {
			return null;
		}
		List<String> result = values.stream().filter(Objects::nonNull).map(v -> v.toString().trim()).filter(v -> !v.isEmpty()).toList();
		// an empty list is no permission for everything
		return result.isEmpty() ? null : result;
	}
}
