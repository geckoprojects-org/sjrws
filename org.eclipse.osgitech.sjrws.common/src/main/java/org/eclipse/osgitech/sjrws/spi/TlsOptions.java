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

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

/**
 * TLS settings, the same for servers and clients and for all transports.
 *
 * @param context              keys and trusted certificates
 * @param protocols            enabled protocol versions, never empty
 * @param cipherSuites         enabled cipher suites, empty for the defaults of the JDK
 * @param clientAuthentication whether a server asks for a client certificate, not used by clients
 */
public record TlsOptions(SSLContext context, List<String> protocols, List<String> cipherSuites,
		ClientAuthentication clientAuthentication) {

	/** Whether clients have to authenticate with a certificate. */
	public enum ClientAuthentication {
		NONE, OPTIONAL, MANDATORY
	}

	/** Path of the key store, enables TLS for a server. */
	public static final String KEYSTORE = "keystore";
	public static final String KEYSTORE_TYPE = "keystore.type";
	public static final String KEYSTORE_PASSWORD = "keystore.password";
	/** File with the password, so that it does not have to be part of the configuration. */
	public static final String KEYSTORE_PASSWORD_FILE = "keystore.password.file";
	/** Path of the trust store. The default are the certificate authorities of the JDK. */
	public static final String TRUSTSTORE = "truststore";
	public static final String TRUSTSTORE_TYPE = "truststore.type";
	public static final String TRUSTSTORE_PASSWORD = "truststore.password";
	public static final String TRUSTSTORE_PASSWORD_FILE = "truststore.password.file";
	public static final String PROTOCOLS = "protocols";
	public static final String CIPHER_SUITES = "ciphers";
	/** One of {@link ClientAuthentication}, the case does not matter. */
	public static final String CLIENT_AUTHENTICATION = "client.auth";

	private static final List<String> SECURE_PROTOCOLS = List.of("TLSv1.3", "TLSv1.2");

	public TlsOptions {
		protocols = List.copyOf(protocols);
		cipherSuites = List.copyOf(cipherSuites);
		if (protocols.isEmpty() || !SECURE_PROTOCOLS.containsAll(protocols)) {
			throw new IllegalArgumentException("Only these protocols are secure: " + SECURE_PROTOCOLS);
		}
	}

	/** Secure defaults for a context. */
	public TlsOptions(SSLContext context, ClientAuthentication clientAuthentication) {
		this(context, SECURE_PROTOCOLS, List.of(), clientAuthentication);
	}

	/**
	 * Reads the settings from properties.
	 *
	 * @param prefix is added to the names of the constants
	 * @return {@code null} if neither a key store nor a trust store nor any other TLS setting is given
	 * @throws IllegalArgumentException if the settings are not usable
	 */
	public static TlsOptions of(Map<String, ?> properties, String prefix) {
		if (properties.keySet().stream().noneMatch(k -> k.startsWith(prefix))) {
			return null;
		}
		Settings settings = new Settings(properties, prefix);
		ClientAuthentication clients = clientAuthentication(settings, prefix);
		if (clients != ClientAuthentication.NONE && settings.text(TRUSTSTORE) == null) {
			throw new IllegalArgumentException(prefix + CLIENT_AUTHENTICATION + " needs " + prefix + TRUSTSTORE
					+ ". Without it every client with a certificate of any public certificate authority would be accepted."
					+ " Set the trust store with the certificates of the clients or of their certificate authority");
		}
		char[] password = null;
		char[] trustPassword = null;
		try {
			password = password(settings, prefix, KEYSTORE_PASSWORD, KEYSTORE_PASSWORD_FILE);
			KeyStore keys = load(settings, prefix, KEYSTORE, KEYSTORE_TYPE, password);
			trustPassword = password(settings, prefix, TRUSTSTORE_PASSWORD, TRUSTSTORE_PASSWORD_FILE);
			KeyStore trusted = load(settings, prefix, TRUSTSTORE, TRUSTSTORE_TYPE, trustPassword);
			List<String> protocols = settings.list(PROTOCOLS);
			List<String> ciphers = settings.list(CIPHER_SUITES);
			return new TlsOptions(context(keys, password, trusted), protocols == null ? SECURE_PROTOCOLS : protocols,
					ciphers == null ? List.of() : ciphers, clients);
		} catch (GeneralSecurityException e) {
			throw new IllegalArgumentException("The keys of " + prefix + KEYSTORE + " or the certificates of " + prefix + TRUSTSTORE
					+ " cannot be used for TLS, so there is no encrypted connection. Check that the private key has the"
					+ " password of its key store", e);
		} finally {
			// also if something failed
			clear(password);
			clear(trustPassword);
		}
	}

	private static ClientAuthentication clientAuthentication(Settings settings, String prefix) {
		String value = settings.text(CLIENT_AUTHENTICATION, "none");
		for (ClientAuthentication each : ClientAuthentication.values()) {
			if (each.name().equalsIgnoreCase(value)) {
				return each;
			}
		}
		throw new IllegalArgumentException(prefix + CLIENT_AUTHENTICATION + " is neither none nor optional nor mandatory");
	}

	/** Creates a context. The arguments can be {@code null} for the defaults of the JDK. */
	public static SSLContext context(KeyStore keys, char[] password, KeyStore trusted) throws GeneralSecurityException {
		if (keys == null && trusted == null) {
			return SSLContext.getDefault();
		}
		KeyManager[] keyManagers = null;
		if (keys != null) {
			KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
			factory.init(keys, password);
			keyManagers = factory.getKeyManagers();
		}
		TrustManager[] trustManagers = null;
		if (trusted != null) {
			TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
			factory.init(trusted);
			trustManagers = factory.getTrustManagers();
		}
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(keyManagers, trustManagers, null);
		return context;
	}

	private static KeyStore load(Settings settings, String prefix, String path, String type, char[] password) {
		String file = settings.text(path);
		if (file == null) {
			return null;
		}
		try (InputStream in = Files.newInputStream(Path.of(file))) {
			KeyStore store = KeyStore.getInstance(settings.text(type, "PKCS12"));
			store.load(in, password);
			return store;
		} catch (GeneralSecurityException | IOException | InvalidPathException e) {
			throw new IllegalArgumentException("The file of " + prefix + path + " cannot be read as a key store, so there is no"
					+ " encrypted connection. Check the path, the format in " + prefix + type + " and the password", e);
		}
	}

	private static char[] password(Settings settings, String prefix, String name, String fileName) {
		String file = settings.text(fileName);
		if (file == null) {
			String password = settings.text(name);
			return password == null ? null : password.toCharArray();
		}
		try {
			return Files.readString(Path.of(file)).strip().toCharArray();
		} catch (IOException | InvalidPathException e) {
			throw new IllegalArgumentException("The file of " + prefix + fileName + " cannot be read, so the key store cannot be"
					+ " opened and there is no encrypted connection. Check the path and the permissions of the file", e);
		}
	}

	private static void clear(char[] password) {
		if (password != null) {
			Arrays.fill(password, ' ');
		}
	}

	/** The parameters for a server socket or an engine of a server. */
	public SSLParameters serverParameters() {
		SSLParameters parameters = clientParameters();
		if (clientAuthentication == ClientAuthentication.MANDATORY) {
			parameters.setNeedClientAuth(true);
		} else if (clientAuthentication == ClientAuthentication.OPTIONAL) {
			parameters.setWantClientAuth(true);
		}
		parameters.setUseCipherSuitesOrder(true);
		return parameters;
	}

	/** The parameters for a client. The transport has to check the host name in addition. */
	public SSLParameters clientParameters() {
		SSLParameters parameters = context.getDefaultSSLParameters();
		parameters.setProtocols(protocols.toArray(String[]::new));
		if (!cipherSuites.isEmpty()) {
			parameters.setCipherSuites(cipherSuites.toArray(String[]::new));
		}
		return parameters;
	}

	/** Secure defaults with the keys and certificates of the JDK. */
	public static TlsOptions defaults() {
		try {
			return new TlsOptions(SSLContext.getDefault(), ClientAuthentication.NONE);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
