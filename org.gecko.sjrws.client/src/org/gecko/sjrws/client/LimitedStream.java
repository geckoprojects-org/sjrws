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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** What an interceptor made of an entity. Fails as soon as more is read than the client may collect. */
final class LimitedStream extends FilterInputStream {

	private final long limit;
	private long rest;

	LimitedStream(InputStream in, long limit) {
		super(in);
		this.limit = limit;
		this.rest = limit;
	}

	private int count(int n) throws IOException {
		if (n > 0) {
			rest -= n;
		}
		if (rest < 0) {
			throw new IOException("The entity of the response has become larger than " + limit + " bytes in an interceptor, for "
					+ "example because that unpacks it. This is the most that is collected in memory, nothing of it is returned. "
					+ "Read the entity as an InputStream, or raise sjrws.client.max.entity.size");
		}
		return n;
	}

	@Override
	public int read() throws IOException {
		int b = super.read();
		count(b < 0 ? 0 : 1);
		return b;
	}

	@Override
	public int read(byte[] bytes, int offset, int length) throws IOException {
		return count(super.read(bytes, offset, length));
	}

	@Override
	public long skip(long n) throws IOException {
		// counted like what is read, in pieces which fit
		return count((int) super.skip(Math.min(n, Integer.MAX_VALUE)));
	}

	@Override
	public boolean markSupported() {
		return false;
	}
}
