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
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.ErrorListener;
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
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

/**
 * XML sources. DTDs and external entities are always rejected (CWE-611, CWE-776), also for a {@link StreamSource}, which the
 * application parses itself: its content is checked before.
 */
@Consumes({ MediaType.APPLICATION_XML, MediaType.TEXT_XML, "application/*+xml" })
@Produces({ MediaType.APPLICATION_XML, MediaType.TEXT_XML, "application/*+xml" })
final class XmlSourceProvider implements MessageBodyReader<Source>, MessageBodyWriter<Source> {

	private static final String DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";

	/**
	 * Without a handler the parsers of the JDK print every malformed document to the standard error stream, where a sender
	 * could fill the log. The exception is reported as usual.
	 */
	private static final class Strict extends DefaultHandler implements ErrorListener {

		static final Strict INSTANCE = new Strict();

		@Override
		public void error(SAXParseException e) throws SAXException {
			throw e;
		}

		@Override
		public void fatalError(SAXParseException e) throws SAXException {
			throw e;
		}

		@Override
		public void warning(TransformerException e) {
			// not an error
		}

		@Override
		public void error(TransformerException e) throws TransformerException {
			throw e;
		}

		@Override
		public void fatalError(TransformerException e) throws TransformerException {
			throw e;
		}
	}

	/*
	 * The factories of the JDK, configured once. They are not required to be thread safe, so they are only used inside of
	 * the synchronized methods. What they create is used by one entity only.
	 */
	private static DocumentBuilderFactory documents;
	private static SAXParserFactory parsers;
	private static TransformerFactory transformers;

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
				return new DOMSource(builder().parse(new ByteArrayInputStream(content)));
			}
			if ((Class<?>) type == StreamSource.class) {
				if (content.length > 0) {
					// the application chooses the parser, which may accept DTDs, so they are searched here
					XMLReader reader = reader();
					reader.setContentHandler(Strict.INSTANCE);
					reader.parse(new InputSource(new ByteArrayInputStream(content)));
				}
				return new StreamSource(new ByteArrayInputStream(content));
			}
			return sax(new InputSource(new ByteArrayInputStream(content)));
		} catch (SAXException e) {
			throw new BadRequestException("The XML document is not valid", e);
		} catch (ParserConfigurationException e) {
			throw new IOException("The XML parser of the JDK does not support the settings which reject DTDs."
					+ " XML entities cannot be read. Use a JDK with the default parser of the java.xml module.", e);
		}
	}

	private static synchronized DocumentBuilder builder() throws ParserConfigurationException {
		if (documents == null) {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultNSInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature(DISALLOW_DOCTYPE, true);
			factory.setXIncludeAware(false);
			factory.setExpandEntityReferences(false);
			documents = factory;
		}
		DocumentBuilder builder = documents.newDocumentBuilder();
		builder.setErrorHandler(Strict.INSTANCE);
		return builder;
	}

	private static synchronized XMLReader reader() throws ParserConfigurationException, SAXException {
		if (parsers == null) {
			SAXParserFactory factory = SAXParserFactory.newDefaultNSInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature(DISALLOW_DOCTYPE, true);
			parsers = factory;
		}
		XMLReader reader = parsers.newSAXParser().getXMLReader();
		reader.setErrorHandler(Strict.INSTANCE);
		return reader;
	}

	private static SAXSource sax(InputSource source) throws ParserConfigurationException, SAXException {
		return new SAXSource(reader(), source);
	}

	private static synchronized Transformer transformer() throws TransformerException {
		if (transformers == null) {
			TransformerFactory factory = TransformerFactory.newDefaultInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
			factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
			factory.setErrorListener(Strict.INSTANCE);
			transformers = factory;
		}
		Transformer transformer = transformers.newTransformer();
		transformer.setErrorListener(Strict.INSTANCE);
		return transformer;
	}

	@Override
	public void writeTo(Source source, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType,
			MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
		try {
			Source effective = source;
			if (source instanceof StreamSource stream && (stream.getInputStream() != null || stream.getReader() != null)) {
				InputSource input = new InputSource(stream.getSystemId());
				input.setByteStream(stream.getInputStream());
				input.setCharacterStream(stream.getReader());
				effective = sax(input);
			}
			Transformer transformer = transformer();
			transformer.setOutputProperty("encoding", BasicProviders.charset(mediaType, headers).name());
			transformer.transform(effective, new StreamResult(out));
		} catch (TransformerException | SAXException | ParserConfigurationException e) {
			throw new IOException("Cannot write the XML document", e);
		}
	}
}
