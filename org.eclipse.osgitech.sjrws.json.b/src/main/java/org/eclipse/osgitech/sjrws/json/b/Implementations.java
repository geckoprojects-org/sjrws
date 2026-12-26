/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.b;

import java.util.Map;
import java.util.function.Supplier;

import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonReaderFactory;
import jakarta.json.JsonWriterFactory;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import jakarta.json.bind.JsonbException;

/**
 * The objects of the implementations of JSON-B and JSON-P which one feature uses. They are expensive, because each creation
 * searches the implementation again, so they are created once when they are needed first. A failed creation is tried again
 * with the next entity, and {@link #release} forgets them, so that an implementation which was installed or replaced later is
 * used without a restart.
 */
final class Implementations {

	private final Supplier<Jsonb> creator;
	private volatile Jsonb jsonb;
	private volatile JsonReaderFactory reader;
	private volatile JsonWriterFactory writer;

	Implementations() {
		this(JsonbBuilder::create);
	}

	/** @param creator searches the implementation of JSON-B */
	Implementations(Supplier<Jsonb> creator) {
		this.creator = creator;
	}

	Jsonb jsonb() {
		Jsonb result = jsonb;
		if (result == null) {
			synchronized (this) {
				result = jsonb;
				if (result == null) {
					try {
						jsonb = result = creator.get();
					} catch (JsonbException | LinkageError e) {
						throw missing("JSON-B, for example Yasson", e);
					}
				}
			}
		}
		return result;
	}

	JsonReaderFactory reader() {
		JsonReaderFactory result = reader;
		if (result == null) {
			synchronized (this) {
				result = reader;
				if (result == null) {
					try {
						reader = result = Json.createReaderFactory(Map.of());
					} catch (JsonException | LinkageError e) {
						throw missing("JSON-P, for example Parsson", e);
					}
				}
			}
		}
		return result;
	}

	JsonWriterFactory writer() {
		JsonWriterFactory result = writer;
		if (result == null) {
			synchronized (this) {
				result = writer;
				if (result == null) {
					try {
						writer = result = Json.createWriterFactory(Map.of());
					} catch (JsonException | LinkageError e) {
						throw missing("JSON-P, for example Parsson", e);
					}
				}
			}
		}
		return result;
	}

	private static IllegalStateException missing(String implementation, Throwable cause) {
		return new IllegalStateException("No implementation of " + implementation + ", could be created."
				+ " JSON entities cannot be read or written until one is available, the next entity tries again."
				+ " Add the implementation to the class path, or in OSGi install it together with a service loader mediator.",
				cause);
	}

	/** Forgets everything, the next entity creates it again. */
	void release() {
		Jsonb old;
		synchronized (this) {
			old = jsonb;
			jsonb = null;
			reader = null;
			writer = null;
		}
		if (old != null) {
			try {
				old.close();
			} catch (Exception e) {
				// nothing of it is used any more
			}
		}
	}
}
