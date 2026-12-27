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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * A name service which does not answer for some names, like one behind a broken network. As the real
 * one, it cannot be interrupted. All other names go to the resolver of the JDK.
 */
public final class StallingResolver extends InetAddressResolverProvider {

	/** Names which start with this get no answer before {@link #release}. */
	static final String PREFIX = "stalls-";
	/** Counts the lookups which wait. */
	static final Semaphore ASKED = new Semaphore(0);
	static volatile CountDownLatch release = new CountDownLatch(1);

	private static final long MAX_NANOS = TimeUnit.SECONDS.toNanos(20);

	@Override
	public InetAddressResolver get(Configuration configuration) {
		InetAddressResolver builtin = configuration.builtinResolver();
		return new InetAddressResolver() {

			@Override
			public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
				if (!host.startsWith(PREFIX)) {
					return builtin.lookupByName(host, policy);
				}
				ASKED.release();
				CountDownLatch end = release;
				long start = System.nanoTime();
				boolean interrupted = false;
				for (long rest = MAX_NANOS; rest > 0; rest = MAX_NANOS - (System.nanoTime() - start)) {
					try {
						if (end.await(rest, TimeUnit.NANOSECONDS)) {
							break;
						}
					} catch (InterruptedException e) {
						interrupted = true;
					}
				}
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
				throw new UnknownHostException(host);
			}

			@Override
			public String lookupByAddress(byte[] address) throws UnknownHostException {
				return builtin.lookupByAddress(address);
			}
		};
	}

	@Override
	public String name() {
		return "stalling";
	}
}
