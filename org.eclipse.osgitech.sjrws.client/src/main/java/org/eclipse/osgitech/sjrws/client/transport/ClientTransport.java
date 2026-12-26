/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.transport;

import java.io.IOException;

import org.osgi.annotation.versioning.ConsumerType;

/**
 * Adapter for an HTTP client. In OSGi it is a service and the one with the highest ranking is used,
 * otherwise it is found by the {@link java.util.ServiceLoader}. Without any the HTTP client of the
 * JDK is used. The property {@link ClientOptions#TRANSPORT} selects one by its name.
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

		/** Terminates all connections and threads. Running requests fail with an {@link IOException}. */
		void close();
	}

	/** The name for {@link ClientOptions#TRANSPORT}, for example {@code jdk}. */
	String name();

	/**
	 * Creates a connector. If the transport is a service, all of its connectors have to be closed when
	 * the service is unregistered. Clients which are still in use then change to another transport.
	 */
	Connector connect(ClientOptions options);
}
