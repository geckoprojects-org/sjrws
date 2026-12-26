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

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.Source;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

/** XML sources. DTDs and external entities are always rejected (CWE-611, CWE-776). */
@Consumes({ MediaType.APPLICATION_XML, MediaType.TEXT_XML, "application/*+xml" })
@Produces({ MediaType.APPLICATION_XML, MediaType.TEXT_XML, "application/*+xml" })
final class XmlSourceProvider implements MessageBodyReader<Source>, MessageBodyWriter<Source> {

	private static final String DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";

	XmlSourceProvider() {
		// fails early if the java.xml module is missing
		TransformerFactory.class.getName();
	}

	@Override
	public boolean isReadable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return type == Source.class || type == StreamSource.class || type == SAXSource.class || type == DOMSource.class;
	}

	@Override
	public boolean isWriteable(Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
		return Source.class.isAssignableFrom(type);
	}

	@Override
	public Source readFrom(Class<Source> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, String> headers, InputStream in) throws IOException {
		byte[] content = in.readAllBytes();
		try {
			if ((Class<?>) type == DOMSource.class) {
				if (content.length == 0) {
					return new DOMSource();
				}
				DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultNSInstance();
				factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
				factory.setFeature(DISALLOW_DOCTYPE, true);
				factory.setXIncludeAware(false);
				factory.setExpandEntityReferences(false);
				return new DOMSource(factory.newDocumentBuilder().parse(new ByteArrayInputStream(content)));
			}
			if ((Class<?>) type == StreamSource.class) {
				// the application chooses the parser and is responsible for its settings
				return new StreamSource(new ByteArrayInputStream(content));
			}
			return sax(new InputSource(new ByteArrayInputStream(content)));
		} catch (SAXException e) {
			throw new BadRequestException("The XML document is not valid", e);
		} catch (ParserConfigurationException e) {
			throw new IOException(e);
		}
	}

	private static XMLReader reader() throws ParserConfigurationException, SAXException {
		SAXParserFactory factory = SAXParserFactory.newDefaultNSInstance();
		factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
		factory.setFeature(DISALLOW_DOCTYPE, true);
		XMLReader reader = factory.newSAXParser().getXMLReader();
		reader.setErrorHandler(null);
		return reader;
	}

	private static SAXSource sax(InputSource source) throws ParserConfigurationException, SAXException {
		return new SAXSource(reader(), source);
	}

	@Override
	public void writeTo(Source source, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
		try {
			TransformerFactory factory = TransformerFactory.newDefaultInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
			factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
			Source effective = source;
			if (source instanceof StreamSource stream && (stream.getInputStream() != null || stream.getReader() != null)) {
				InputSource input = new InputSource(stream.getSystemId());
				input.setByteStream(stream.getInputStream());
				input.setCharacterStream(stream.getReader());
				effective = sax(input);
			}
			Transformer transformer = factory.newTransformer();
			transformer.setOutputProperty("encoding", BasicProviders.charset(mediaType).name());
			transformer.transform(effective, new StreamResult(out));
		} catch (TransformerException | SAXException | ParserConfigurationException e) {
			throw new IOException("Cannot write the XML document", e);
		}
	}
}
