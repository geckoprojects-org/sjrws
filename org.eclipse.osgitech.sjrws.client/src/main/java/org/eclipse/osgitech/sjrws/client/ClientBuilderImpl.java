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

import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;

import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;
import org.eclipse.osgitech.sjrws.spi.TlsOptions.ClientAuthentication;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Feature;

/** Creates clients, each with connections of its own. */
public final class ClientBuilderImpl extends ClientBuilder {

	private static final Map<String, Object> NO_DEFAULTS = Map.of();

	/** Standard property which disables the search for features. */
	private static final String LOAD_SERVICES = "jakarta.ws.rs.loadServices";

	private final Map<String, Object> defaults;
	private final Supplier<ExtensionSet> extensions;
	private Config config = new Config(RuntimeType.CLIENT);
	private SSLContext sslContext;
	private KeyStore keyStore;
	private char[] keyPassword;
	private KeyStore trustStore;
	private ExecutorService executor;
	private Duration connectTimeout;
	private Duration readTimeout;

	/** For the {@link java.util.ServiceLoader}. */
	public ClientBuilderImpl() {
		this(NO_DEFAULTS, null);
	}

	/**
	 * @param defaults   settings which are used if the builder has no value of its own. They are not
	 *                   visible in the configuration of the client, as they can contain passwords
	 * @param extensions see {@link ClientImpl}, {@code null} if there are none
	 */
	public ClientBuilderImpl(Map<String, Object> defaults, Supplier<ExtensionSet> extensions) {
		this.defaults = defaults;
		this.extensions = extensions;
	}

	@Override
	public ClientBuilder withConfig(Configuration configuration) {
		config = new Config(RuntimeType.CLIENT, configuration);
		return this;
	}

	@Override
	public ClientBuilder sslContext(SSLContext context) {
		sslContext = notNull(context);
		keyStore = null;
		trustStore = null;
		return this;
	}

	@Override
	public ClientBuilder keyStore(KeyStore store, char[] password) {
		keyStore = notNull(store);
		keyPassword = notNull(password).clone();
		sslContext = null;
		return this;
	}

	@Override
	public ClientBuilder trustStore(KeyStore store) {
		trustStore = notNull(store);
		sslContext = null;
		return this;
	}

	private static <T> T notNull(T value) {
		if (value == null) {
			throw new NullPointerException("Argument must not be null");
		}
		return value;
	}

	/**
	 * Not supported: the client always checks host names. Silently ignoring the verifier would
	 * be a surprise, and a verifier which accepts everything is a vulnerability (CWE-297).
	 */
	@Override
	public ClientBuilder hostnameVerifier(HostnameVerifier verifier) {
		if (verifier != null) {
			throw new UnsupportedOperationException("Host names are always verified, use a trust store instead");
		}
		return this;
	}

	@Override
	public ClientBuilder executorService(ExecutorService service) {
		executor = notNull(service);
		return this;
	}

	@Override
	public ClientBuilder scheduledExecutorService(ScheduledExecutorService service) {
		// reconnecting event sources wait in a virtual thread, so no scheduler is needed
		notNull(service);
		return this;
	}

	@Override
	public ClientBuilder connectTimeout(long timeout, TimeUnit unit) {
		connectTimeout = duration(timeout, unit);
		return this;
	}

	@Override
	public ClientBuilder readTimeout(long timeout, TimeUnit unit) {
		readTimeout = duration(timeout, unit);
		return this;
	}

	private static Duration duration(long timeout, TimeUnit unit) {
		if (timeout < 0) {
			throw new IllegalArgumentException("The timeout is negative");
		}
		return Duration.of(timeout, unit.toChronoUnit());
	}

	/** The same as on the server. Without OSGi only, there extensions are services. */
	private static void loadFeatures(Config config) {
		Config.Context context = new Config.Context(config);
		for (Feature feature : ServiceLoader.load(Feature.class)) {
			if (!config.isRegistered(feature.getClass())) {
				context.register(feature);
			}
		}
	}

	@Override
	public Client build() {
		TlsOptions tls = null;
		if (sslContext != null || keyStore != null || trustStore != null) {
			try {
				tls = new TlsOptions(sslContext != null ? sslContext : TlsOptions.context(keyStore, keyPassword, trustStore),
						ClientAuthentication.NONE);
			} catch (GeneralSecurityException e) {
				throw new IllegalStateException("The key store or trust store cannot be used", e);
			}
		}
		Config complete = new Config(RuntimeType.CLIENT, config);
		if (extensions == null && !"false".equals(String.valueOf(config.getProperty(LOAD_SERVICES)))) {
			loadFeatures(complete);
		}
		Map<String, Object> properties = new HashMap<>(defaults);
		properties.putAll(config.getProperties());
		Supplier<ExtensionSet> source = extensions;
		if (source == null) {
			ExtensionSet none = new ExtensionSet(List.of());
			source = () -> none;
		}
		return new ClientImpl(complete,
				new Connections(properties, tls, executor, connectTimeout, readTimeout), false, source);
	}

	private Config.Context context() {
		return new Config.Context(config);
	}

	@Override
	public Configuration getConfiguration() {
		return config;
	}

	@Override
	public ClientBuilder property(String name, Object value) {
		context().property(name, value);
		return this;
	}

	@Override
	public ClientBuilder register(Class<?> type) {
		context().register(type);
		return this;
	}

	@Override
	public ClientBuilder register(Class<?> type, int priority) {
		context().register(type, priority);
		return this;
	}

	@Override
	public ClientBuilder register(Class<?> type, Class<?>... contracts) {
		context().register(type, contracts);
		return this;
	}

	@Override
	public ClientBuilder register(Class<?> type, Map<Class<?>, Integer> contracts) {
		context().register(type, contracts);
		return this;
	}

	@Override
	public ClientBuilder register(Object component) {
		context().register(component);
		return this;
	}

	@Override
	public ClientBuilder register(Object component, int priority) {
		context().register(component, priority);
		return this;
	}

	@Override
	public ClientBuilder register(Object component, Class<?>... contracts) {
		context().register(component, contracts);
		return this;
	}

	@Override
	public ClientBuilder register(Object component, Map<Class<?>, Integer> contracts) {
		context().register(component, contracts);
		return this;
	}
}
