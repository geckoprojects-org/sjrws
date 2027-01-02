/*
 * Copyright (c) 2027 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.apache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Map;

import org.apache.hc.core5.util.TimeValue;
import org.gecko.sjrws.client.transport.ClientOptions;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.spi.TlsOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sun.net.httpserver.HttpServer;

/** The pool has no limit, so a connection which is not given back would stay there until the client is closed. */
@Timeout(30)
class PoolTest {

	@Test
	void abortedResponsesGiveTheirConnectionBack() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, 0);
			exchange.getResponseBody().write(new byte[1_000_000]);
			exchange.close();
		});
		server.start();
		ApacheConnector connector = (ApacheConnector) new ApacheClientTransport().connect(
				new ClientOptions(Duration.ofSeconds(5), Duration.ofSeconds(5), null, TlsOptions.defaults(), null, Map.of()));
		try {
			URI uri = URI.create("http://localhost:" + server.getAddress().getPort() + "/");
			for (int i = 0; i < 20; i++) {
				try (InputStream body = connector.send(new TransportRequest("GET", uri, Map.of(), null, 0)).body()) {
					body.read();
					assertEquals(1, connector.connections.getTotalStats().getLeased());
				}
				assertEquals(0, connector.connections.getTotalStats().getLeased());
				assertEquals(0, connector.connections.getTotalStats().getAvailable());
			}
		} finally {
			connector.close();
			server.stop(0);
		}
	}

	/** After a burst nobody may send the request which used to close the connections. */
	@Test
	void unusedConnectionsAreClosedWithoutAnotherRequest() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, 2);
			exchange.getResponseBody().write(new byte[2]);
			exchange.close();
		});
		server.start();
		ApacheConnector connector = new ApacheClientTransport().connect(new ClientOptions(Duration.ofSeconds(5), Duration.ofSeconds(5),
				null, TlsOptions.defaults(), null, Map.of()), TimeValue.ofMilliseconds(300));
		try {
			URI uri = URI.create("http://localhost:" + server.getAddress().getPort() + "/");
			// the second round finds out whether it also works after the pool was empty
			for (int i = 0; i < 2; i++) {
				try (InputStream body = connector.send(new TransportRequest("GET", uri, Map.of(), null, 0)).body()) {
					assertEquals(2, body.readAllBytes().length);
				}
				assertEquals(1, connector.connections.getTotalStats().getAvailable());
				for (long begin = System.nanoTime(); connector.connections.getTotalStats().getAvailable() > 0;) {
					assertTrue(System.nanoTime() - begin < 5_000_000_000L, "the connection is still open");
					Thread.sleep(20);
				}
			}
		} finally {
			connector.close();
			server.stop(0);
		}
	}
}
