/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.gecko.sjrws.common.UriUtil;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.MultivaluedMap;

/** The form in a request entity, either URL encoded or multipart. */
final class FormData {

	static final FormData EMPTY = new FormData("", List.of());

	private final String encoded;
	private final List<EntityPart> parts;
	/** The parameters of an encoded form, which is parsed once and not for each of them. Only used by the thread of the request. */
	private MultivaluedMap<String, String> decoded;
	private MultivaluedMap<String, String> raw;

	FormData(String encoded, List<EntityPart> parts) {
		this.encoded = encoded;
		this.parts = parts;
	}

	EntityPart part(String name) {
		List<EntityPart> found = parts(name);
		return found.isEmpty() ? null : found.get(0);
	}

	List<EntityPart> parts(String name) {
		return parts.stream().filter(p -> name.equals(p.getName())).toList();
	}

	List<String> values(String name, boolean decode) {
		try {
			if (encoded != null) {
				return parameters(decode).get(name);
			}
			List<String> result = new ArrayList<>();
			for (EntityPart part : parts(name)) {
				result.add(part.getContent(String.class));
			}
			return result;
		} catch (IllegalArgumentException | IOException e) {
			throw new BadRequestException("The form is not valid: " + e.getMessage(), e);
		}
	}

	private MultivaluedMap<String, String> parameters(boolean decode) {
		if (decode) {
			if (decoded == null) {
				decoded = UriUtil.parseForm(encoded, true);
			}
			return decoded;
		}
		if (raw == null) {
			raw = UriUtil.parseForm(encoded, false);
		}
		return raw;
	}
}
