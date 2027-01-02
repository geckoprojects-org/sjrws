/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;

import javax.net.ssl.SSLException;

import org.gecko.sjrws.client.transport.ClientOptions;

/**
 * Says in one sentence why a request got no response, in the same words for every transport: what
 * happened, what that means and what to check. The exception of the HTTP client stays the cause. Its
 * text is not repeated, as it can be pages long and can contain what the server sent.
 */
final class Failures {

	private static final int MAX_DEPTH = 12;

	private Failures() {
	}

	/**
	 * @param waitSetting the setting for the time until the response
	 * @param closed      whether the client was closed in the meantime
	 */
	static String describe(Throwable failure, URI uri, ClientOptions options, String waitSetting, boolean closed) {
		String server = uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
		if (closed) {
			return "The client was closed while the request to " + server + " was running, so there is no response. "
					+ "The server may have processed the request";
		}
		boolean timeout = false;
		boolean ended = false;
		Throwable last = failure;
		int depth = 0;
		for (Throwable t = failure; t != null && depth < MAX_DEPTH; t = t.getCause(), depth++) {
			last = t;
			String name = t.getClass().getSimpleName();
			if (t instanceof UnknownHostException || t instanceof UnresolvedAddressException) {
				return "The host name of " + server + " cannot be resolved, so nothing was sent. Check the name and the "
						+ "name service of this machine";
			} else if (t instanceof SSLException) {
				return "No secure connection to " + server + ", so nothing was sent: the certificate is not trusted or not for "
						+ "this host name, or client and server have no TLS version or cipher in common. Check the trust store, "
						+ "see the settings " + ClientOptions.TLS + "*";
			} else if (name.contains("ConnectTimeout")) {
				return connectTimeout(server, options);
			} else if (t instanceof ConnectException || t instanceof NoRouteToHostException) {
				return "Cannot connect to " + server + ", so nothing was sent: nobody listens there or the host is not "
						+ "reachable. Check the address, the server and the network";
			}
			timeout |= name.contains("Timeout");
			ended |= t instanceof EOFException || t instanceof ClosedChannelException || name.contains("Closed")
					|| name.contains("NoHttpResponse");
		}
		if (timeout) {
			// some HTTP clients use the same exception for both
			return String.valueOf(last.getMessage()).contains("onnect") ? connectTimeout(server, options)
					: "No response from " + server + " within " + options.readTimeout().toMillis() + " ms, which includes "
							+ "sending the request. The server may still process it. Check the server, or raise " + waitSetting
							+ ", for example for a large upload";
		}
		if (ended) {
			return "The connection to " + server + " was closed before the response was complete. The server may have "
					+ "processed the request. Check the server and the proxies on the way to it";
		}
		return "The request to " + server + " failed without a response (" + last.getClass().getSimpleName() + "). The "
				+ "server may have processed it. The cause of this exception has the details";
	}

	private static String connectTimeout(String server, ClientOptions options) {
		return "No connection to " + server + " within " + options.connectTimeout().toMillis() + " ms, so nothing was "
				+ "sent. Check the address and the network, or raise " + ClientOptions.CONNECT_TIMEOUT;
	}
}
