/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.netty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.client.transport.TransportRequest;
import org.eclipse.osgitech.sjrws.client.transport.TransportResponse;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What cannot be seen from outside of the connector. */
@Timeout(30)
class NettyConnectorTest {

	/** A client which talks to many servers over time must not remember all of them. */
	@Test
	void serversWithoutConnectionAreForgotten() throws Exception {
		CountDownLatch read = new CountDownLatch(1);
		NettyConnector connector = new NettyConnector(new ClientOptions(Duration.ofSeconds(5), Duration.ofSeconds(5), null,
				TlsOptions.defaults(), Runnable::run, Map.of()));
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			Thread.ofVirtual().start(() -> {
				try (Socket socket = server.accept()) {
					InputStream in = socket.getInputStream();
					// until the empty line
					for (int ends = 0; ends < 2;) {
						int b = in.read();
						ends = b == '\n' ? ends + 1 : b == '\r' ? ends : 0;
					}
					socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
					socket.getOutputStream().flush();
					read.await(10, TimeUnit.SECONDS);
				} catch (Exception e) {
					// the test fails without a response
				}
			});
			TransportResponse response = connector.send(new TransportRequest("GET",
					URI.create("http://127.0.0.1:" + server.getLocalPort() + "/"), Map.of(), null, 0));
			assertEquals("ok", new String(response.body().readAllBytes(), StandardCharsets.US_ASCII));
			long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (connector.idle.isEmpty()) {
				assertTrue(System.nanoTime() < end, "the connection is kept for the next request");
				Thread.sleep(5);
			}
			// the server closes the connection
			read.countDown();
			while (!connector.idle.isEmpty()) {
				assertTrue(System.nanoTime() < end, "still known: " + connector.idle);
				Thread.sleep(5);
			}
		} finally {
			connector.close();
		}
	}
}
