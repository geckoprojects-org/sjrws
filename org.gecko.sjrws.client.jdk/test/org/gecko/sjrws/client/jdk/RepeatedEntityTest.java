/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.jdk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

class RepeatedEntityTest {

	/** The HTTP client asks again when it repeats a request. It must not get what is left of the stream. */
	@Test
	void entityWhichWasReadIsNotSentAgain() throws IOException {
		byte[] entity = { 1, 2, 3 };
		Supplier<InputStream> bodies = JdkClientTransport.JdkConnector.once(new ByteArrayInputStream(entity));
		assertArrayEquals(entity, bodies.get().readAllBytes());
		assertThrows(IOException.class, () -> bodies.get().readAllBytes());
	}
}
