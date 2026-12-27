/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.apache;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.osgitech.sjrws.client.transport.ClientOptions;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport.Connector;
import org.eclipse.osgitech.sjrws.client.transport.TransportRequest;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The caller does the exchange, but must not be caught in the lookup of a host name: that has no time
 * limit and cannot be interrupted. Uses {@link StallingResolver}.
 */
@Timeout(30)
class LookupTest {

	private Connector connector;

	@BeforeEach
	void open() {
		StallingResolver.release = new CountDownLatch(1);
		connector = new ApacheClientTransport().connect(
				new ClientOptions(Duration.ofSeconds(5), Duration.ofMillis(700), null, TlsOptions.defaults(), null, Map.of()));
	}

	@AfterEach
	void close() {
		StallingResolver.release.countDown();
		connector.close();
	}

	private void get(String host) throws IOException, InterruptedException {
		connector.send(new TransportRequest("GET", URI.create("http://" + StallingResolver.PREFIX + host + ".invalid/"), Map.of(), null, 0));
	}

	@Test
	void readTimeoutEndsTheLookup() {
		long start = System.nanoTime();
		assertThrows(SocketTimeoutException.class, () -> get("timeout"));
		assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "the timeout came too late");
	}

	@Test
	void interruptEndsTheLookup() throws Exception {
		for (boolean virtual : new boolean[] { true, false }) {
			AtomicReference<Throwable> result = new AtomicReference<>();
			Runnable task = () -> {
				try {
					get("interrupt-" + virtual);
				} catch (IOException | InterruptedException e) {
					result.set(e);
				}
			};
			Thread thread = virtual ? Thread.ofVirtual().start(task) : Thread.ofPlatform().start(task);
			assertTrue(StallingResolver.ASKED.tryAcquire(10, TimeUnit.SECONDS), "nobody asked for the address");
			thread.interrupt();
			thread.join(5000);
			assertTrue(result.get() instanceof InterruptedException, () -> virtual + ": " + result.get());
		}
	}
}
