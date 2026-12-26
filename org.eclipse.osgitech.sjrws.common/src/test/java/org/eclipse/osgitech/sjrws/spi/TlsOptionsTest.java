/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.security.KeyStore;
import java.util.Map;

import org.eclipse.osgitech.sjrws.spi.TlsOptions.ClientAuthentication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TlsOptionsTest {

	private static final String PREFIX = "test.tls.";

	@TempDir
	File folder;

	private static String failure(Map<String, ?> properties) {
		return assertThrows(IllegalArgumentException.class, () -> TlsOptions.of(properties, PREFIX)).getMessage();
	}

	private String emptyStore() throws Exception {
		File file = new File(folder, "trust.p12");
		KeyStore store = KeyStore.getInstance("PKCS12");
		store.load(null, null);
		try (OutputStream out = new FileOutputStream(file)) {
			store.store(out, "secret".toCharArray());
		}
		return file.toString();
	}

	@Test
	void noSettingsMeanNoTls() {
		assertNull(TlsOptions.of(Map.of("test.other", 1), PREFIX));
	}

	/** Otherwise every certificate of a public certificate authority would open the door. */
	@Test
	void clientAuthenticationNeedsATrustStore() throws Exception {
		for (String value : new String[] { "mandatory", "OPTIONAL" }) {
			String message = failure(Map.of(PREFIX + "client.auth", value));
			assertTrue(message.contains(PREFIX + "client.auth") && message.contains(PREFIX + "truststore"), message);
		}
		assertEquals(ClientAuthentication.NONE, TlsOptions.of(Map.of(PREFIX + "client.auth", "none"), PREFIX).clientAuthentication());
		assertEquals(ClientAuthentication.MANDATORY,
				TlsOptions.of(Map.of(PREFIX + "client.auth", "Mandatory", PREFIX + "truststore", emptyStore(),
						PREFIX + "truststore.password", "secret"), PREFIX).clientAuthentication());
	}

	@Test
	void messagesNameThePropertyButNotItsValue() throws Exception {
		String message = failure(Map.of(PREFIX + "client.auth", "always\nforged"));
		assertTrue(message.contains(PREFIX + "client.auth"), message);
		assertFalse(message.contains("forged"), message);

		message = failure(Map.of(PREFIX + "keystore", new File(folder, "missing.p12").toString()));
		assertTrue(message.contains(PREFIX + "keystore"), message);

		message = failure(Map.of(PREFIX + "truststore", emptyStore(), PREFIX + "truststore.password", "wrong"));
		assertTrue(message.contains(PREFIX + "truststore"), message);
		assertFalse(message.contains("wrong"), message);

		message = failure(Map.of(PREFIX + "keystore.password.file", new File(folder, "missing").toString()));
		assertTrue(message.contains(PREFIX + "keystore.password.file"), message);
	}
}
