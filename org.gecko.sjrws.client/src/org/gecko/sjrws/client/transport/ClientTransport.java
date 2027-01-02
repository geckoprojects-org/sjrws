/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.transport;

import java.io.IOException;

import org.osgi.annotation.versioning.ConsumerType;

/**
 * Adapter for an HTTP client. In OSGi it is a service, otherwise it is found by the
 * {@link java.util.ServiceLoader}. The property {@link ClientOptions#TRANSPORT} selects one by its
 * name, a client whose transport is missing does not work. Without the property {@code jdk} is used,
 * and if it is missing the best one of the others.
 */
@ConsumerType
public interface ClientTransport {

	/** Connections with the same settings, used by one {@link jakarta.ws.rs.client.Client}. */
	@ConsumerType
	interface Connector {

		/**
		 * Sends a request and waits for the headers of the response. Is called by many threads at the
		 * same time.
		 * <ul>
		 * <li>Redirects must not be followed, and no cookies must be stored.</li>
		 * <li>The certificate and the host name must be checked.</li>
		 * <li>The read timeout ends with the headers, the caller takes care of the body.</li>
		 * </ul>
		 *
		 * @throws IOException          if there is no complete response, in case of a timeout a
		 *                              {@link java.net.SocketTimeoutException} or one of its own
		 * @throws InterruptedException if the thread was interrupted, the request is cancelled then
		 */
		TransportResponse send(TransportRequest request) throws IOException, InterruptedException;

		/**
		 * Whether the character, which is U+00FF at most, is sent as one byte in the value of a header. Some HTTP
		 * clients replace characters without a message, so a request with one of them is not sent.
		 */
		default boolean sendsInHeader(char character) {
			return true;
		}

		/** Terminates all connections and threads. Running requests fail with an {@link IOException}. Can be called repeatedly. */
		void close();
	}

	/** The name for {@link ClientOptions#TRANSPORT}, for example {@code jdk}. */
	String name();

	/**
	 * Creates a connector. When the transport is a service and is unregistered, all of its connectors
	 * are closed before the service is returned, so it does not have to know them.
	 */
	Connector connect(ClientOptions options);
}
