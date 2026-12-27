/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.nano;

import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;
import java.util.function.BiFunction;

/**
 * The parser is recursive, deeply nested arrays would exhaust the stack (CWE-674), and it converts a number of any length,
 * which takes time that grows with the square of the digits (CWE-400).
 */
final class DepthLimit extends FilterReader {

	static final int MAX_DEPTH = 100;
	/** More digits than any number type of Java needs that an application reads without knowing about it. */
	static final int MAX_NUMBER_LENGTH = 1000;

	private final BiFunction<String, Throwable, RuntimeException> failure;
	private int depth;
	private boolean text;
	private boolean escaped;
	private int number;

	/** @param failure creates the exception from message and cause */
	DepthLimit(Reader in, BiFunction<String, Throwable, RuntimeException> failure) {
		super(in);
		this.failure = failure;
	}

	@Override
	public int read() throws IOException {
		int c = super.read();
		if (c >= 0) {
			check((char) c);
		}
		return c;
	}

	@Override
	public int read(char[] buffer, int offset, int length) throws IOException {
		int count = super.read(buffer, offset, length);
		for (int i = 0; i < count; i++) {
			check(buffer[offset + i]);
		}
		return count;
	}

	private void check(char c) {
		if (text) {
			if (escaped) {
				escaped = false;
			} else if (c == '\\') {
				escaped = true;
			} else if (c == '"') {
				text = false;
			}
			return;
		}
		if (c >= '0' && c <= '9' || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
			if (++number > MAX_NUMBER_LENGTH) {
				throw failure.apply("A number of the JSON entity has more than " + MAX_NUMBER_LENGTH + " characters", null);
			}
			return;
		}
		number = 0;
		switch (c) {
		case '"' -> text = true;
		case '[', '{' -> {
			if (++depth > MAX_DEPTH) {
				throw failure.apply("The JSON entity is nested too deeply", null);
			}
		}
		case ']', '}' -> depth--;
		default -> {
			// not relevant
		}
		}
	}
}
