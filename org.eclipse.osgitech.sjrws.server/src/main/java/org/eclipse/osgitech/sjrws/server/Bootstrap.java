/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLContext;

import org.eclipse.osgitech.sjrws.common.Injector;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport.Connector;
import org.eclipse.osgitech.sjrws.spi.ServerProvider;
import org.eclipse.osgitech.sjrws.spi.TlsOptions;
import org.eclipse.osgitech.sjrws.spi.TlsOptions.ClientAuthentication;

import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.SeBootstrap.Configuration;
import jakarta.ws.rs.SeBootstrap.Configuration.SSLClientAuthentication;
import jakarta.ws.rs.core.Application;

/** Starts applications without OSGi, see {@link SeBootstrap}. */
public final class Bootstrap implements ServerProvider {

	private static final int HTTP_PORT = 8080;
	private static final int HTTPS_PORT = 8443;

	private final ServerTransport transport;

	/** Used by the {@link ServiceLoader}. */
	public Bootstrap() {
		this(null);
	}

	public Bootstrap(ServerTransport transport) {
		this.transport = transport;
	}

	private ServerTransport transport() {
		if (transport != null) {
			return transport;
		}
		Iterator<ServerTransport> found = ServiceLoader.load(ServerTransport.class).iterator();
		if (!found.hasNext()) {
			found = ServiceLoader.load(ServerTransport.class, Bootstrap.class.getClassLoader()).iterator();
		}
		if (!found.hasNext()) {
			throw new UnsupportedOperationException("There is no HTTP server on the class path");
		}
		return found.next();
	}

	@Override
	public <T> T createEndpoint(Application application, Class<T> endpointType) {
		Router router = new Router(ServerOptions.of(application.getProperties()));
		T endpoint = transport().createEndpoint(router, router.options(), endpointType);
		if (endpoint == null) {
			throw new IllegalArgumentException("Endpoints of type " + endpointType.getName() + " are not supported");
		}
		router.setApplications(List.of(ApplicationHandler.of(application, "")));
		return endpoint;
	}

	@Override
	public CompletionStage<SeBootstrap.Instance> bootstrap(Class<? extends Application> application,
			Configuration configuration) {
		return CompletableFuture.supplyAsync(
				() -> start(new Injector(type -> null).create(application), configuration), Thread::startVirtualThread);
	}

	@Override
	public CompletionStage<SeBootstrap.Instance> bootstrap(Application application, Configuration configuration) {
		return CompletableFuture.supplyAsync(() -> start(application, configuration), Thread::startVirtualThread);
	}

	private SeBootstrap.Instance start(Application application, Configuration configuration) {
		boolean https = "HTTPS".equalsIgnoreCase(configuration.protocol());
		rejectTlsProperties(configuration);
		Map<String, Object> properties = new HashMap<>();
		for (String name : List.of(ServerOptions.MAX_ENTITY_SIZE, ServerOptions.MAX_HEADER_SIZE, ServerOptions.MAX_REQUESTS,
				ServerOptions.MAX_SUSPENDED, ServerOptions.SUSPEND_TIMEOUT, ServerOptions.MAX_CONNECTIONS, ServerOptions.REQUEST_TIMEOUT, ServerOptions.IDLE_TIMEOUT,
				ServerOptions.SHUTDOWN_TIMEOUT, ServerOptions.ALLOWED_HOSTS, ServerOptions.SECURITY_HEADERS)) {
			Object value = configuration.property(name);
			if (value != null) {
				properties.put(name, value);
			}
		}
		int port = configuration.port();
		properties.put(ServerOptions.HOST, configuration.host());
		properties.put(ServerOptions.PORT, port != Configuration.DEFAULT_PORT ? port : https ? HTTPS_PORT : HTTP_PORT);
		Router router = new Router(ServerOptions.of(properties, https ? tls(configuration) : null));
		ApplicationHandler handler = ApplicationHandler.of(application, ApplicationHandler.normalizeBase(configuration.rootPath()));
		router.setApplications(List.of(handler));
		try {
			Connector connector = transport().start(router, router.options());
			return new Instance(connector, new ActualConfiguration(configuration, connector.port()), handler, new AtomicBoolean(),
					router.options().shutdownTimeout());
		} catch (IOException e) {
			throw new IllegalStateException("The server cannot be started", e);
		}
	}

	/**
	 * Here TLS is switched on by the protocol and nothing else. Somebody who sets a key store as in
	 * the whiteboard must not believe that the server uses it.
	 */
	private static void rejectTlsProperties(Configuration configuration) {
		for (String name : List.of(TlsOptions.KEYSTORE, TlsOptions.KEYSTORE_TYPE, TlsOptions.KEYSTORE_PASSWORD,
				TlsOptions.KEYSTORE_PASSWORD_FILE, TlsOptions.TRUSTSTORE, TlsOptions.TRUSTSTORE_TYPE, TlsOptions.TRUSTSTORE_PASSWORD,
				TlsOptions.TRUSTSTORE_PASSWORD_FILE, TlsOptions.PROTOCOLS, TlsOptions.CIPHER_SUITES, TlsOptions.CLIENT_AUTHENTICATION)) {
			if (configuration.property(ServerOptions.TLS + name) != null) {
				throw new IllegalArgumentException(ServerOptions.TLS + name + " is not read by SeBootstrap, so the server "
						+ "would not use it and is not started. Remove all " + ServerOptions.TLS + "* properties and use "
						+ "protocol(\"HTTPS\"), sslContext(...) and sslClientAuthentication(...) of the configuration instead");
			}
		}
	}

	private static TlsOptions tls(Configuration configuration) {
		SSLContext context = configuration.sslContext();
		SSLClientAuthentication authentication = configuration.sslClientAuthentication();
		return new TlsOptions(context == null ? TlsOptions.defaults().context() : context,
				authentication == null ? ClientAuthentication.NONE : ClientAuthentication.valueOf(authentication.name()));
	}

	/** The configuration with the port which is really used. */
	private record ActualConfiguration(Configuration configured, int actualPort) implements Configuration {

		@Override
		public Object property(String name) {
			return Configuration.PORT.equals(name) ? Integer.valueOf(actualPort) : configured.property(name);
		}
	}

	/** @param graceSeconds how long running requests may take when the server is stopped */
	private record Instance(Connector connector, Configuration configuration, ApplicationHandler handler, AtomicBoolean retired,
			int graceSeconds) implements SeBootstrap.Instance {

		private record Result(Connector connector) implements StopResult {

			@Override
			public <T> T unwrap(Class<T> nativeClass) {
				return nativeClass.cast(connector);
			}
		}

		@Override
		public CompletionStage<StopResult> stop() {
			return CompletableFuture.supplyAsync(() -> {
				connector.stop(graceSeconds);
				if (retired.compareAndSet(false, true)) {
					// ends the components of the application as soon as its last request is complete
					handler.retire(() -> {
					});
				}
				return new Result(connector);
			}, Thread::startVirtualThread);
		}

		@Override
		public <T> T unwrap(Class<T> nativeClass) {
			return nativeClass.cast(connector);
		}
	}
}
