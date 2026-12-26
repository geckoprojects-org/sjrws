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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.MediaType;

class EntityTest {

	private static final ProviderRegistry PROVIDERS = new ProviderRegistry(new Config(RuntimeType.SERVER), new Injector(type -> null));

	private static Object read(Class<?> type, String content, Consumer<Runnable> atEnd) throws IOException {
		return MessageBodies.read(PROVIDERS, List.of(), type, type, ResponseImpl.NO_ANNOTATIONS,
				MediaType.APPLICATION_OCTET_STREAM_TYPE, new Headers<>(),
				new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), new HashMap<>(), atEnd);
	}

	@Test
	void temporaryFilesAreDeletedAtTheEndOfTheRequest() throws IOException {
		List<Runnable> atEnd = new ArrayList<>();
		Path path = (Path) read(Path.class, "path", atEnd::add);
		File file = (File) read(File.class, "file", atEnd::add);
		assertEquals("path", Files.readString(path));
		assertEquals("file", Files.readString(file.toPath()));
		// other entities have nothing to release
		assertEquals("text", read(String.class, "text", atEnd::add));
		assertEquals(2, atEnd.size());
		// the application is allowed to move or delete the file itself
		Files.delete(path);
		atEnd.forEach(Runnable::run);
		assertFalse(Files.exists(path));
		assertFalse(file.exists());
	}

	@Test
	void temporaryFileBelongsToTheCallerWithoutARequest() throws IOException {
		File file = (File) read(File.class, "file", null);
		try {
			assertTrue(file.exists());
		} finally {
			Files.delete(file.toPath());
		}
	}
}
