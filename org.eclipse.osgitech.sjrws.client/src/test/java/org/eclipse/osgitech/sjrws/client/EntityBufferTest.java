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


import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class EntityBufferTest {

	private static byte[] bytes(int length) {
		byte[] result = new byte[length];
		for (int i = 0; i < length; i++) {
			result[i] = (byte) (i * 31);
		}
		return result;
	}

	/** A transport sees by this type that the entity is in memory. */
	@Test
	void contentIsInMemory() throws IOException {
		try (EntityBuffer buffer = new EntityBuffer()) {
			buffer.write(bytes(10));
			assertTrue(buffer.content() instanceof ByteArrayInputStream);
		}
	}

	/** An entity which was written as a whole fills the array, and a copy would be as much memory again. */
	@Test
	void entityWrittenAsAWholeIsHandedOverWithoutACopy() throws IOException {
		byte[] entity = bytes(200_000);
		try (EntityBuffer buffer = new EntityBuffer()) {
			buffer.write(entity);
			InputStream first = buffer.content();
			byte[] all = first.readAllBytes();
			assertArrayEquals(entity, all);
			assertEquals(-1, first.read());
			assertEquals(0, first.readAllBytes().length);
			// the same array again shows that there was no copy
			assertSame(all, buffer.content().readAllBytes());
		}
	}

	@Test
	void entityWrittenInPiecesIsComplete() throws IOException {
		byte[] entity = bytes(100_000);
		try (EntityBuffer buffer = new EntityBuffer()) {
			for (int i = 0; i < entity.length; i += 777) {
				buffer.write(entity, i, Math.min(777, entity.length - i));
			}
			assertEquals(entity.length, buffer.size());
			assertArrayEquals(entity, buffer.content().readAllBytes());
			InputStream content = buffer.content();
			assertEquals(entity[0] & 0xff, content.read());
			byte[] rest = content.readAllBytes();
			assertEquals(entity.length - 1, rest.length);
			assertEquals(entity[1], rest[0]);
		}
	}

	@Test
	void emptyEntity() throws IOException {
		try (EntityBuffer buffer = new EntityBuffer()) {
			assertEquals(0, buffer.content().readAllBytes().length);
			assertEquals(-1, buffer.content().read());
		}
	}

	/** The stream of the JDK hands over pieces of a few kilobytes, each of them a copy and a write of its own. */
	@Test
	void contentIsTransferredWithOneWrite() throws IOException {
		byte[] entity = bytes(200_000);
		List<Integer> writes = new ArrayList<>();
		byte[] target = new byte[entity.length];
		OutputStream out = new OutputStream() {

			private int position;

			@Override
			public void write(int b) {
				write(new byte[] { (byte) b }, 0, 1);
			}

			@Override
			public void write(byte[] piece, int offset, int length) {
				writes.add(length);
				System.arraycopy(piece, offset, target, position, length);
				position += length;
			}
		};
		try (EntityBuffer buffer = new EntityBuffer()) {
			buffer.write(entity, 0, 150_000);
			buffer.write(entity, 150_000, 50_000);
			InputStream content = buffer.content();
			assertEquals(entity.length, content.transferTo(out));
			assertEquals(List.of(entity.length), writes);
			assertArrayEquals(entity, target);
			assertEquals(-1, content.read());
		}
	}
}
