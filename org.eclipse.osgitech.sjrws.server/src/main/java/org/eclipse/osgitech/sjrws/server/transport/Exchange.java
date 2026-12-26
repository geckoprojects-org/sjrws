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

	/** The user as authenticated by the transport or {@code null}. */
	default SecurityContext securityContext() {
		return null;
	}

	/** Gives access to objects of the transport for {@code @Context} injection. */
	default <T> T unwrap(Class<T> type) {
		return null;
	}

	/**
	 * Called when the application is known, before {@link #unwrap}. Transports with sessions keep
	 * those of different applications apart.
	 */
	default void selected(String applicationPath) {
		// most transports have no sessions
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
	 * Sends status and headers, called at most once. Header names and values are already checked.
	 *
	 * @param headers must not be changed. Content-Length is only contained for the answer to a HEAD
	 *                request, in all other cases the transport adds it
	 * @param length  length of the body, 0 if there is none and -1 if it is not known
	 * @return the body, {@code flush()} must send everything which was written so far to the client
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
