/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;


import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Collects the entity of a request whose length has to be known before it is sent, and hands it to the
 * transport without a copy. The stream of the JDK copies the bytes when they are taken out and again
 * when they are written to another stream, which is as much memory as the entity for each of them.
 */
final class EntityBuffer extends ByteArrayOutputStream {

	/** Reads the collected bytes. Only the transport gets it, and nobody writes to the buffer after that. */
	private static final class Content extends ByteArrayInputStream {

		Content(byte[] bytes, int length) {
			super(bytes, 0, length);
		}

		/** The array itself if it is filled completely, which it is when the entity was written as a whole. */
		@Override
		public synchronized byte[] readAllBytes() {
			if (pos != 0 || count != buf.length) {
				return super.readAllBytes();
			}
			pos = count;
			return buf;
		}

		/** One write of everything. The stream of the JDK copies in pieces, as it does not trust the target. */
		@Override
		public synchronized long transferTo(OutputStream out) throws IOException {
			int length = count - pos;
			out.write(buf, pos, length);
			pos = count;
			return length;
		}
	}

	/** What was written so far. Call it once, when the entity is complete. */
	InputStream content() {
		return new Content(buf, count);
	}
}
