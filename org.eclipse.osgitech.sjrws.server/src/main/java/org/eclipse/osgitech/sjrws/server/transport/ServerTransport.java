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
import java.net.URI;
import java.util.Collection;
import java.util.List;

import org.osgi.annotation.versioning.ConsumerType;

/**
 * Adapter for an HTTP server. In OSGi it is a service and the one with the highest ranking is used,
 * otherwise it is found by the {@link java.util.ServiceLoader}.
 */
@ConsumerType
public interface ServerTransport {

	/** A running server. */
	@ConsumerType
	interface Connector {

		/** The port on which the server listens. */
		int port();

		/**
		 * Base addresses of a server which was not started by the transport, for example because it
		 * only adds itself to an existing one. Empty if they follow from the options.
		 */
		default List<URI> endpoints() {
			return List.of();
		}

		/**
		 * Tells which applications exist, each time they change. Only of interest if the transport has to
		 * announce them elsewhere, the handler already knows them.
		 *
		 * @param basePaths of all applications, without a slash at the end. Empty for the root
		 */
		default void setApplications(Collection<String> basePaths) {
			// a server of its own forwards all requests
		}

		/**
		 * Whether the server has to be started again, because the {@link #endpoints()} it was started
		 * with are no longer those of the server it was added to. In OSGi the transport modifies the
		 * properties of its service when that can be the case.
		 */
		default boolean isStale() {
			return false;
		}

		/**
		 * The path of the web server in front of the paths of all applications, if the server is the one
		 * of others. The default is the path of the first of the {@link #endpoints()}.
		 *
		 * @return "" for none, otherwise with a leading and without a trailing slash
		 */
		default String outerPath() {
			List<URI> all = endpoints();
			String path = all.isEmpty() ? null : all.get(0).getPath();
			return path == null || path.equals("/") ? "" : path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
		}


		/**
		 * Stops the server and releases all of its threads and ports before it returns.
		 *
		 * @param graceSeconds how long running requests may take to complete
		 */
		void stop(int graceSeconds);
	}

	/**
	 * Starts a server. Can be called several times for independent servers.
	 *
	 * @param handler processes the requests
	 * @param options address, limits and TLS settings. The transport has to apply all of them
	 * @throws UnavailableException if it cannot be started until the options or the environment change
	 * @throws IOException          if the server cannot be started, nothing must be left behind
	 */
	Connector start(RequestHandler handler, ServerOptions options) throws IOException;

	/** Adapts the options, called before {@link #start} for the options of the whole server. */
	default ServerOptions adapt(ServerOptions options) {
		return options;
	}

	/** Creates an endpoint for an existing server, {@code null} if the type is not supported. */
	default <T> T createEndpoint(RequestHandler handler, ServerOptions options, Class<T> type) {
		return null;
	}
}
