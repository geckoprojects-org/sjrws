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
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;

import jakarta.activation.DataSource;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

/** Data sources. Only loaded if the activation API is available. */
@Produces({ MediaType.APPLICATION_OCTET_STREAM, MediaType.WILDCARD })
final class DataSourceProvider implements MessageBodyReader<DataSource>, MessageBodyWriter<DataSource> {

	private record Content(byte[] bytes, String getContentType) implements DataSource {

		@Override
		public InputStream getInputStream() {
			return new ByteArrayInputStream(bytes);
		}

		@Override
		public OutputStream getOutputStream() throws IOException {
			throw new IOException("The data source is read-only");
		}

		@Override
		public String getName() {
			return "";
		}
	}

	@Override
	public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return type == DataSource.class;
	}

	@Override
	public boolean isWriteable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return DataSource.class.isAssignableFrom(type);
	}

	@Override
	public DataSource readFrom(Class<DataSource> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, String> headers, InputStream in) throws IOException {
		return new Content(in.readAllBytes(), MediaTypes.toString(mediaType));
	}

	@Override
	public void writeTo(DataSource source, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
		if (source.getContentType() != null && MediaTypes.specificity(mediaType) < 2) {
			headers.putSingle(HttpHeaders.CONTENT_TYPE, source.getContentType());
		}
		try (InputStream in = source.getInputStream()) {
			in.transferTo(out);
		}
	}
}
