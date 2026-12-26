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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;

/**
 * multipart/form-data, RFC 7578. The total size is limited by the caller, the number of parts and
 * the size of their headers here.
 */
final class MultipartFormat {

	static final int MAX_PARTS = 128;
	static final int MAX_HEADER_BYTES = 8 * 1024;

	private static final byte[] HEADER_END = { '\r', '\n', '\r', '\n' };

	private MultipartFormat() {
	}

	static List<EntityPart> read(InputStream in, MediaType mediaType) throws IOException {
		String boundary = mediaType.getParameters().get("boundary");
		byte[] body = in.readAllBytes();
		if (body.length == 0) {
			return new ArrayList<>();
		}
		if (boundary == null || boundary.isEmpty() || boundary.length() > 70) {
			throw new BadRequestException("The multipart boundary is missing or not valid");
		}
		byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
		byte[] innerDelimiter = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
		int position = indexOf(body, delimiter, 0);
		if (position < 0) {
			throw new BadRequestException("The multipart boundary was not found");
		}
		position += delimiter.length;
		List<EntityPart> parts = new ArrayList<>();
		while (true) {
			if (matches(body, position, (byte) '-', (byte) '-')) {
				return parts;
			}
			while (position < body.length && (body[position] == ' ' || body[position] == '\t')) {
				position++;
			}
			if (!matches(body, position, (byte) '\r', (byte) '\n')) {
				throw new BadRequestException("The multipart body is not valid");
			}
			if (parts.size() == MAX_PARTS) {
				throw new BadRequestException("The multipart body has too many parts");
			}
			int headerEnd = indexOf(body, HEADER_END, position);
			int end = indexOf(body, innerDelimiter, position);
			if (headerEnd < 0 || end < 0 || headerEnd > end || headerEnd - position > MAX_HEADER_BYTES) {
				throw new BadRequestException("The multipart body is not valid");
			}
			int start = headerEnd + HEADER_END.length;
			parts.add(part(new String(body, position, headerEnd - position, StandardCharsets.UTF_8), body, start,
					Math.max(0, end - start)));
			position = end + innerDelimiter.length;
		}
	}

	private static EntityPart part(String headerBlock, byte[] body, int start, int length) {
		Headers<String> headers = new Headers<>();
		for (String line : headerBlock.split("\r\n")) {
			int colon = line.indexOf(':');
			if (colon > 0) {
				headers.add(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
			}
		}
		Map<String, String> disposition = new HashMap<>();
		String value = headers.getFirst(HttpHeaders.CONTENT_DISPOSITION);
		if (value != null) {
			for (String parameter : HeaderUtil.split(value, ';')) {
				int eq = parameter.indexOf('=');
				if (eq > 0) {
					disposition.put(parameter.substring(0, eq).trim().toLowerCase(Locale.ROOT), unescape(parameter.substring(eq + 1)));
				}
			}
		}
		if (disposition.get("name") == null) {
			throw new BadRequestException("A part of the multipart body has no name");
		}
		String type = headers.getFirst(HttpHeaders.CONTENT_TYPE);
		MediaType mediaType;
		try {
			mediaType = type == null ? MediaType.TEXT_PLAIN_TYPE : MediaTypes.parse(type);
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("The media type of a part is not valid", e);
		}
		return new EntityPartImpl(disposition.get("name"), fileName(disposition.get("filename")), mediaType, headers,
				new ByteArrayInputStream(body, start, length));
	}

	/** Browsers escape quotes as %22, backslashes are part of file names from Windows. */
	private static String unescape(String value) {
		String v = value.trim();
		if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
			v = v.substring(1, v.length() - 1).replace("\\\"", "\"");
		}
		return v.replace("%22", "\"");
	}

	/** Only the last path element, a file name from outside must never choose a directory (CWE-22). */
	private static String fileName(String name) {
		if (name == null) {
			return null;
		}
		String last = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
		return last.equals("..") || last.equals(".") || last.indexOf('\0') >= 0 ? "" : last;
	}

	private static boolean matches(byte[] body, int position, byte a, byte b) {
		return position + 1 < body.length && body[position] == a && body[position + 1] == b;
	}

	private static int indexOf(byte[] body, byte[] pattern, int from) {
		outer: for (int i = from; i <= body.length - pattern.length; i++) {
			for (int j = 0; j < pattern.length; j++) {
				if (body[i + j] != pattern[j]) {
					continue outer;
				}
			}
			return i;
		}
		return -1;
	}

	static void write(List<EntityPart> parts, MediaType mediaType, MultivaluedMap<String, Object> headers, OutputStream out)
			throws IOException {
		String boundary = mediaType.getParameters().get("boundary");
		if (boundary == null) {
			boundary = UUID.randomUUID().toString();
			Map<String, String> parameters = new HashMap<>(mediaType.getParameters());
			parameters.put("boundary", boundary);
			headers.putSingle(HttpHeaders.CONTENT_TYPE, new MediaType("multipart", "form-data", parameters));
		}
		HeaderUtil.checked(boundary);
		for (EntityPart part : parts) {
			StringBuilder sb = new StringBuilder(128).append("--").append(boundary).append("\r\n");
			sb.append("Content-Disposition: form-data; name=\"").append(escape(part.getName())).append('"');
			part.getFileName().ifPresent(name -> sb.append("; filename=\"").append(escape(name)).append('"'));
			sb.append("\r\nContent-Type: ").append(HeaderUtil.checked(MediaTypes.toString(part.getMediaType()))).append("\r\n");
			part.getHeaders().forEach((name, values) -> {
				if (!name.equalsIgnoreCase(HttpHeaders.CONTENT_DISPOSITION) && !name.equalsIgnoreCase(HttpHeaders.CONTENT_TYPE)) {
					values.forEach(v -> sb.append(HeaderUtil.checked(name)).append(": ").append(HeaderUtil.checked(v)).append("\r\n"));
				}
			});
			out.write(sb.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
			if (part instanceof EntityPartImpl impl) {
				impl.writeContent(out);
			} else {
				// a part of another implementation, whose stream nobody else closes
				try (InputStream content = part.getContent()) {
					content.transferTo(out);
				}
			}
			out.write('\r');
			out.write('\n');
		}
		out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
	}

	private static String escape(String value) {
		return value.replace("\r", "%0D").replace("\n", "%0A").replace("\"", "%22");
	}
}
