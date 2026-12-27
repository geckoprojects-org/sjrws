/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

import org.osgi.annotation.versioning.ConsumerType;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.SecurityContext;

/**
 * An HTTP request with its response, implemented by a transport.
 * <p>
 * The request is only read by the thread which calls {@link RequestHandler#handle}. The response can
 * be sent by another thread, but never by two at the same time.
 */
@ConsumerType
public interface Exchange {

	/**
	 * Length for {@link #commit} of a response which has no body by definition: the answer to a HEAD
	 * request and those with the status 1xx, 204 or 304. Its headers describe the body which is not sent.
	 */
	long NO_BODY = -2;

	String method();

	/** The path of the request target as it was received, not decoded. */
	String rawPath();

	/** The query as it was received or {@code null}. */
	String rawQuery();

	/** The request headers. The map must be case-insensitive. */
	MultivaluedMap<String, String> headers();

	/** The request body, without any transfer encoding. Empty if there is none. */
	InputStream body();

	/** Whether the connection to the client is encrypted. */
	boolean secure();

	/** Host and port of the local socket, used if the request has no Host header. */
	String localAuthority();

	/**
	 * The user as authenticated by the transport or {@code null}. Without a user the handler takes the
	 * one of {@link #clientCertificates()}.
	 */
	default SecurityContext securityContext() {
		return null;
	}

	/**
	 * The TLS session of the connection, {@code null} without TLS or if the transport cannot tell. The
	 * application gets it with {@code @Context}.
	 */
	default SSLSession sslSession() {
		return null;
	}

	/**
	 * The certificates with which the client has proven its identity in the TLS handshake, its own
	 * first. {@code null} if it has none. Only what the server itself has verified, never the content of
	 * a header, which every client can send.
	 */
	default X509Certificate[] clientCertificates() {
		SSLSession session = sslSession();
		if (session == null) {
			return null;
		}
		try {
			Certificate[] chain = session.getPeerCertificates();
			return chain.length > 0 && chain[0] instanceof X509Certificate ? Arrays.copyOf(chain, chain.length, X509Certificate[].class)
					: null;
		} catch (SSLPeerUnverifiedException | ArrayStoreException e) {
			// the usual case: the client was not asked for a certificate or has none
			return null;
		}
	}

	/** Gives access to objects of the transport for {@code @Context} injection. */
	default <T> T unwrap(Class<T> type) {
		return null;
	}

	/**
	 * Called if the response can be completed after {@link RequestHandler#handle} returns or by another
	 * thread, always before anything of it is sent. Without this call the exchange is closed when the
	 * method returns.
	 */
	default void suspend() {
		// nothing to do for most transports
	}

	/**
	 * Registers what has to happen if the client closes the connection before the response is complete.
	 * Called at most once, after {@link #suspend()}. Without it a suspended request and an event stream
	 * keep their memory and their connection until something is written for them.
	 *
	 * @param listener called at most once and by any thread, also an I/O thread: it does not block. The
	 *                 transport must not keep it longer than the exchange
	 * @return whether the transport notices a client which is gone. If not, the handler ends suspended
	 *         requests only with their timeout and writes a comment to silent event streams now and then
	 */
	default boolean onDisconnect(Runnable listener) {
		return false;
	}

	/**
	 * Whether the transport goes on reading when the response says {@code Connection: close} although
	 * the client may still be sending the request: it drops what arrives after the response, see
	 * {@link Lingering}, so that the client gets the response at once and is not reset before it has
	 * read it. For a transport which cannot do that, the handler drops the rest before the response
	 * where it knows that nobody reads it.
	 */
	default boolean lingers() {
		return false;
	}

	/**
	 * Sends status and headers, called at most once. Header names and values are already checked.
	 *
	 * @param headers must not be changed. Content-Length is only contained with {@link #NO_BODY}, if the
	 *                length of the body which is not sent is known. In all other cases the transport adds it
	 * @param length  length of the body: 0 if it is empty, which the transport announces with
	 *                {@code Content-Length: 0}, and -1 if it is not known. With {@link #NO_BODY} the
	 *                transport sends the headers as they are. It must neither add a Content-Length or
	 *                Transfer-Encoding of its own nor send anything of a body
	 * @return the body, {@code flush()} must send everything which was written so far to the client.
	 *         What is written to the body of a response without one is dropped
	 */
	OutputStream commit(int status, MultivaluedMap<String, String> headers, long length) throws IOException;

	/** Completes the exchange, called exactly once unless {@link #abort()} is called. */
	void close();

	/**
	 * Terminates the connection, so that the client can detect an incomplete response. Can be called
	 * more than once, and by another thread while the response is sent.
	 */
	void abort();
}
