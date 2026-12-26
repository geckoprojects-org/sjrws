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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.osgitech.sjrws.common.UriUtil;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.EntityPart;

/** The form in a request entity, either URL encoded or multipart. */
final class FormData {

	static final FormData EMPTY = new FormData("", List.of());

	private final String encoded;
	private final List<EntityPart> parts;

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
				return UriUtil.parseQuery(encoded, decode).get(name);
			}
			List<String> result = new ArrayList<>();
			for (EntityPart part : parts(name)) {
				result.add(part.getContent(String.class));
			}
			return result;
		} catch (IllegalArgumentException | IOException e) {
			throw new BadRequestException("The form is not valid", e);
		}
	}
}
