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

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;

import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.ContextLookup;
import org.eclipse.osgitech.sjrws.common.UriBuilderImpl;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.UriBuilder;

/** A client. Only public for reflective access to its methods. */
public final class ClientImpl extends Config.Base<Client> implements Client {

	/** Something that needs the components of a client. */
	interface Task<T, X extends Exception> {
		T run(ClientRuntime runtime) throws X;
	}

	private final Config config;
	private final Connections connections;
	private final boolean shared;
	private final Supplier<ExtensionSet> extensions;
	private volatile boolean closed;

	/**
	 * @param shared     whether others use the connections, too, so that closing this client does not close them
	 * @param extensions returns the current extensions, {@code null} if the client cannot be used at the moment
	 */
	public ClientImpl(Config config, Connections connections, boolean shared, Supplier<ExtensionSet> extensions) {
		this.config = config;
		this.connections = connections;
		this.shared = shared;
		this.extensions = extensions;
	}

	void checkOpen() {
		if (closed) {
			throw new IllegalStateException("The client is closed");
		}
	}

	/**
	 * Runs a task with the extensions which are available now. They are not released before it is
	 * complete.
	 */
	<T, X extends Exception> T with(Config configuration, Task<T, X> task) throws X {
		checkOpen();
		if (!connections.usage().enter()) {
			throw new IllegalStateException("The client was replaced, get the service again");
		}
		try {
			ExtensionSet set = enter();
			try {
				ClientRuntime runtime = set.runtime(configuration);
				return ScopedValue.where(ContextLookup.CURRENT, runtime).<T, X>call(() -> task.run(runtime));
			} finally {
				set.leave();
			}
		} finally {
			connections.usage().leave();
		}
	}

	private ExtensionSet enter() {
		for (;;) {
			ExtensionSet set = extensions.get();
			if (set == null) {
				throw new IllegalStateException("The client is not available, it was removed or a required extension is missing");
			}
			// a set is replaced before it is retired, so the next attempt gets another one
			if (set.enter()) {
				return set;
			}
		}
	}

	ClientTransport.Connector connector() {
		checkOpen();
		return connections.connector();
	}

	ExecutorService executor() {
		return connections.executor();
	}

	Duration readTimeout() {
		return connections.options().readTimeout();
	}

	@Override
	protected Config config() {
		checkOpen();
		return config;
	}

	@Override
	protected Client self() {
		return this;
	}

	@Override
	public Configuration getConfiguration() {
		return config();
	}

	@Override
	public void close() {
		closed = true;
		if (!shared) {
			connections.close();
		}
	}

	@Override
	public WebTarget target(String uri) {
		if (uri == null) {
			throw new NullPointerException("The URI is null");
		}
		return target(new UriBuilderImpl().uri(uri));
	}

	@Override
	public WebTarget target(URI uri) {
		if (uri == null) {
			throw new NullPointerException("The URI is null");
		}
		return target(new UriBuilderImpl().uri(uri));
	}

	@Override
	public WebTarget target(UriBuilder builder) {
		if (builder == null) {
			throw new NullPointerException("The URI builder is null");
		}
		checkOpen();
		return new TargetImpl(this, builder.clone(), config);
	}

	@Override
	public WebTarget target(Link link) {
		return target(link.getUriBuilder());
	}

	@Override
	public Invocation.Builder invocation(Link link) {
		WebTarget target = target(link);
		return link.getType() == null ? target.request() : target.request(link.getType());
	}

	@Override
	public SSLContext getSslContext() {
		checkOpen();
		return connections.options().tls().context();
	}

	@Override
	public HostnameVerifier getHostnameVerifier() {
		checkOpen();
		return HttpsURLConnection.getDefaultHostnameVerifier();
	}
}
