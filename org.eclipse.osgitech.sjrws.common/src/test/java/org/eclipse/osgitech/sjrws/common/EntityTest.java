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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;

import javax.xml.transform.Source;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;


import jakarta.ws.rs.BadRequestException;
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

	private static Source xml(Class<? extends Source> type, String content) throws IOException {
		return (Source) MessageBodies.read(PROVIDERS, List.of(), type, type, ResponseImpl.NO_ANNOTATIONS,
				MediaType.APPLICATION_XML_TYPE, new Headers<>(), new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)),
				new HashMap<>(), null);
	}

	@Test
	void xmlIsRejectedWithoutOutput() throws Exception {
		String malformed = "<a><b></a>";
		String entity = "<!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><a>&x;</a>";
		PrintStream standard = System.err;
		ByteArrayOutputStream printed = new ByteArrayOutputStream();
		System.setErr(new PrintStream(printed, true));
		try {
			assertEquals("a", ((Document) ((DOMSource) xml(DOMSource.class, "<a><b/></a>")).getNode()).getDocumentElement().getTagName());
			assertNotNull(xml(StreamSource.class, "<a><b/></a>"));
			assertNotNull(xml(StreamSource.class, ""));
			for (String invalid : new String[] { malformed, entity }) {
				assertThrows(BadRequestException.class, () -> xml(DOMSource.class, invalid));
				// the application parses this one itself, possibly with a parser which reads DTDs
				assertThrows(BadRequestException.class, () -> xml(StreamSource.class, invalid));
				SAXSource sax = (SAXSource) xml(SAXSource.class, invalid);
				assertThrows(SAXException.class, () -> sax.getXMLReader().parse(sax.getInputSource()));
			}
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			assertThrows(IOException.class,
					() -> MessageBodies.write(PROVIDERS, List.of(), new StreamSource(new StringReader(malformed)), StreamSource.class,
							StreamSource.class, ResponseImpl.NO_ANNOTATIONS, MediaType.APPLICATION_XML_TYPE, new Headers<>(), out,
							new HashMap<>()));
		} finally {
			System.setErr(standard);
		}
		assertEquals("", printed.toString());
	}
}
