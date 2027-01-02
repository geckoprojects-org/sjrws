/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import javax.xml.transform.Source;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;


import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.MessageBodyReader;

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

	private static final MediaType MULTIPART = MediaType.valueOf("multipart/form-data; boundary=b");

	@Test
	void multipartDoesNotDependOnTheLanguageOfTheSystem() throws IOException {
		String body = "--b\r\nContent-Disposition: form-data; name=\"f\"; FILENAME=\"x.txt\"\r\n\r\nline\r\n--b--\r\n";
		Locale standard = Locale.getDefault();
		// its lower case I has no dot
		Locale.setDefault(Locale.forLanguageTag("tr-TR"));
		try {
			assertEquals("x.txt", MultipartFormat.read(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), MULTIPART)
					.get(0).getFileName().orElseThrow());
		} finally {
			Locale.setDefault(standard);
		}
	}

	/** A part of another implementation. */
	private record Part(String getName, MediaType getMediaType, InputStream getContent) implements EntityPart {

		@Override
		public Optional<String> getFileName() {
			return Optional.empty();
		}

		@Override
		public <T> T getContent(Class<T> type) {
			throw new UnsupportedOperationException();
		}

		@Override
		public <T> T getContent(GenericType<T> type) {
			throw new UnsupportedOperationException();
		}

		@Override
		public MultivaluedMap<String, String> getHeaders() {
			return new Headers<>();
		}
	}

	@Test
	void partsOfOtherImplementations() throws IOException {
		AtomicBoolean closed = new AtomicBoolean();
		InputStream content = new ByteArrayInputStream(new byte[] { 'x' }) {
			@Override
			public void close() {
				closed.set(true);
			}
		};
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		MultipartFormat.write(List.of(new Part("a", MediaType.TEXT_PLAIN_TYPE, content)), MULTIPART, new Headers<>(), out);
		assertTrue(closed.get());
		assertEquals("--b\r\nContent-Disposition: form-data; name=\"a\"\r\nContent-Type: text/plain\r\n\r\nx\r\n--b--\r\n",
				out.toString(StandardCharsets.UTF_8));
		// a line break in the type of a part would add a header or a part
		MediaType type = new MediaType("text", "plain", Map.of("a", "b\r\nX-Evil: 1"));
		assertThrows(IllegalArgumentException.class,
				() -> MultipartFormat.write(List.of(new Part("a", type, content)), MULTIPART, new Headers<>(), out));
		MediaType boundary = new MediaType("multipart", "form-data", Map.of("boundary", "b\r\n\r\nx"));
		assertThrows(IllegalArgumentException.class,
				() -> MultipartFormat.write(List.of(new Part("a", MediaType.TEXT_PLAIN_TYPE, content)), boundary, new Headers<>(), out));
	}

	@Test
	void unknownCharsetIsNotAnnounced() throws IOException {
		MediaType type = MediaType.valueOf("text/plain; charset=klingon");
		MultivaluedMap<String, Object> headers = new Headers<>();
		headers.putSingle(HttpHeaders.CONTENT_TYPE, type);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		MessageBodies.write(PROVIDERS, List.of(), "\u20ac", String.class, String.class, ResponseImpl.NO_ANNOTATIONS, type, headers,
				out, new HashMap<>());
		assertEquals("\u20ac", out.toString(StandardCharsets.UTF_8));
		assertEquals("text/plain;charset=UTF-8", MessageHeaders.string(headers, HttpHeaders.CONTENT_TYPE));
		// a known one stays
		type = MediaType.valueOf("text/plain; charset=ISO-8859-1");
		headers.putSingle(HttpHeaders.CONTENT_TYPE, type);
		out.reset();
		MessageBodies.write(PROVIDERS, List.of(), "\u00e4", String.class, String.class, ResponseImpl.NO_ANNOTATIONS, type, headers,
				out, new HashMap<>());
		assertEquals(1, out.size());
		assertEquals(type, headers.getFirst(HttpHeaders.CONTENT_TYPE));
	}

	@Test
	void booleanEntityIsTrueOrFalse() throws IOException {
		MediaType text = MediaType.TEXT_PLAIN_TYPE;
		for (String valid : new String[] { "true", "FALSE" }) {
			assertEquals(Boolean.valueOf(valid), MessageBodies.read(PROVIDERS, List.of(), Boolean.class, Boolean.class,
					ResponseImpl.NO_ANNOTATIONS, text, new Headers<>(), new ByteArrayInputStream(valid.getBytes(StandardCharsets.UTF_8)),
					new HashMap<>()));
		}
		for (String invalid : new String[] { "yes", "1", " true" }) {
			assertThrows(BadRequestException.class, () -> MessageBodies.read(PROVIDERS, List.of(), boolean.class, boolean.class,
					ResponseImpl.NO_ANNOTATIONS, text, new Headers<>(), new ByteArrayInputStream(invalid.getBytes(StandardCharsets.UTF_8)),
					new HashMap<>()));
		}
	}

	@Test
	void orderOfTheProvidersIsRememberedWithALimit() {
		ProviderRegistry providers = new ProviderRegistry(new Config(RuntimeType.SERVER), new Injector(type -> null));
		MessageBodyReader<String> text = providers.getMessageBodyReader(String.class, String.class, ResponseImpl.NO_ANNOTATIONS,
				MediaType.TEXT_PLAIN_TYPE);
		assertNotNull(text);
		assertEquals(1, providers.orders());
		// neither parameters nor upper case make another order
		assertSame(text, providers.getMessageBodyReader(String.class, String.class, ResponseImpl.NO_ANNOTATIONS,
				MediaType.valueOf("TEXT/Plain; charset=utf-8")));
		assertEquals(1, providers.orders());
		assertNotNull(providers.getMessageBodyWriter(String.class, String.class, ResponseImpl.NO_ANNOTATIONS, MediaType.TEXT_PLAIN_TYPE));
		assertNotNull(providers.getMessageBodyReader(byte[].class, byte[].class, ResponseImpl.NO_ANNOTATIONS, MediaType.TEXT_PLAIN_TYPE));
		assertEquals(3, providers.orders());
		// the media type is chosen by the sender
		for (int i = 0; i < 3 * ProviderRegistry.MAX_ORDERS; i++) {
			assertSame(text, providers.getMessageBodyReader(String.class, String.class, ResponseImpl.NO_ANNOTATIONS,
					new MediaType("text", "x" + i)));
			assertTrue(providers.orders() <= ProviderRegistry.MAX_ORDERS);
		}
		assertSame(text, providers.getMessageBodyReader(String.class, String.class, ResponseImpl.NO_ANNOTATIONS, MediaType.TEXT_PLAIN_TYPE));
		assertNull(providers.getMessageBodyReader(Thread.class, Thread.class, ResponseImpl.NO_ANNOTATIONS, MediaType.TEXT_PLAIN_TYPE));
	}

	private static ResponseImpl received(String announced, String content, long limit) {
		Headers<Object> headers = new Headers<>();
		if (announced != null) {
			headers.putSingle(HttpHeaders.CONTENT_LENGTH, announced);
		}
		return new ResponseImpl(Response.Status.OK, headers, new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)),
				(type, genericType, annotations, in) -> new String(in.readAllBytes(), StandardCharsets.UTF_8), limit);
	}

	/** The announced length only says how large the array for a small entity is: what arrives is the entity. */
	@Test
	void entityIsCompleteWhateverLengthIsAnnounced() {
		String large = "x".repeat(40_000);
		String larger = "y".repeat(300_000);
		for (String announced : new String[] { null, "0", "3", "4", "5", "nothing", "39999", "40000", "50000", "300000", "400000" }) {
			assertEquals("text", received(announced, "text", 400_000).readEntity(String.class), announced);
			assertEquals("", received(announced, "", 400_000).readEntity(String.class), announced);
			assertEquals(large, received(announced, large, 400_000).readEntity(String.class), announced);
			assertEquals(larger, received(announced, larger, 400_000).readEntity(String.class), announced);
		}
		// and the limit counts what arrives
		assertEquals("text", received("4", "text", 4).readEntity(String.class));
		for (String announced : new String[] { null, "3", "4", "5" }) {
			assertThrows(ProcessingException.class, () -> received(announced, "texts", 4).readEntity(String.class), announced);
		}
	}

	/** Remembers the arrays which a reader of the entity has handed in. */
	private static final class Recorder extends ByteArrayInputStream {

		private final List<byte[]> seen = new ArrayList<>();

		Recorder(int length) {
			super(new byte[length]);
		}

		@Override
		public synchronized int read(byte[] bytes, int offset, int length) {
			if (seen.isEmpty() || seen.get(seen.size() - 1) != bytes) {
				seen.add(bytes);
			}
			return super.read(bytes, offset, length);
		}
	}

	private static byte[] collected(Recorder content, long announced) {
		Headers<Object> headers = new Headers<>();
		headers.putSingle(HttpHeaders.CONTENT_LENGTH, announced);
		return new ResponseImpl(Response.Status.OK, headers, content, (type, genericType, annotations, in) -> in.readAllBytes(),
				10_000_000).readEntity(byte[].class);
	}

	/** Collecting pieces and copying them into the result would be twice the memory of the entity. */
	@Test
	void entityWithAnAnnouncedLengthIsReadIntoOneArray() {
		Recorder content = new Recorder(200_000);
		byte[] result = collected(content, 200_000);
		assertEquals(200_000, result.length);
		assertEquals(1, content.seen.size());
		assertSame(result, content.seen.get(0));
	}

	/** The array is there before the bytes are, so a server must not get much memory by announcing them (CWE-770). */
	@Test
	void announcedLengthReservesLittleMemory() {
		Recorder content = new Recorder(10);
		assertEquals(10, collected(content, 9_000_000).length);
		for (byte[] array : content.seen) {
			assertTrue(array.length <= 256 * 1024, "an array of " + array.length + " bytes for an entity of 10");
		}
	}

	/** An uploaded entity is not for the other users of the machine (CWE-377, CWE-732). */
	@Test
	@EnabledOnOs({ OS.LINUX, OS.MAC })
	void temporaryFilesCanOnlyBeReadByTheOwner() throws IOException {
		List<Runnable> atEnd = new ArrayList<>();
		try {
			Path path = (Path) read(Path.class, "path", atEnd::add);
			File file = (File) read(File.class, "file", atEnd::add);
			assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)), "entity as Path");
			assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())), "entity as File");
		} finally {
			atEnd.forEach(Runnable::run);
		}
	}

	@SuppressWarnings("unchecked")
	private static MultivaluedMap<String, String> readForm(String form) throws IOException {
		return (MultivaluedMap<String, String>) MessageBodies.read(PROVIDERS, List.of(), MultivaluedMap.class,
				new GenericType<MultivaluedMap<String, String>>() {
				}.getType(), ResponseImpl.NO_ANNOTATIONS, MediaType.APPLICATION_FORM_URLENCODED_TYPE, new Headers<>(),
				new ByteArrayInputStream(form.getBytes(StandardCharsets.US_ASCII)), new HashMap<>(), null);
	}

	/**
	 * The memory of a request is planned with the size of its entity. A form of many short parameters needs up
	 * to 36 times as much, so their number has a limit (CWE-770).
	 */
	@Test
	void formsHaveALimitedNumberOfParameters() throws IOException {
		assertEquals(1000, readForm("a&".repeat(1000)).get("a").size());
		BadRequestException e = assertThrows(BadRequestException.class, () -> readForm("a&".repeat(1001)));
		assertTrue(e.getMessage().contains("more than 1000 parameters"), e.getMessage());
	}
}
