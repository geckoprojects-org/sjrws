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
	 * The right to use the connections and the extensions as they are now. They are not released before
	 * the last holder has given it back: the request, and the response until it is read or closed.
	 */
	final class Lease {

		private final ExtensionSet set;
		private final ClientRuntime runtime;
		/** Guarded by this. */
		private int holders = 1;

		private Lease(ExtensionSet set, ClientRuntime runtime) {
			this.set = set;
			this.runtime = runtime;
		}

		/** @return {@code false} if everything is released already. Otherwise {@link #release()} has to follow */
		synchronized boolean retain() {
			if (holders == 0) {
				return false;
			}
			holders++;
			return true;
		}

		/** Once for the lease itself and for each successful {@link #retain()}. */
		void release() {
			synchronized (this) {
				if (--holders > 0) {
					return;
				}
			}
			try {
				set.leave();
			} finally {
				connections.usage().leave();
			}
		}

		<T, X extends Exception> T call(Task<T, X> task) throws X {
			return ScopedValue.where(ContextLookup.CURRENT, runtime).<T, X>call(() -> task.run(runtime));
		}
	}

	/** @throws IllegalStateException if the client cannot be used any more, or not at the moment */
	Lease enter(Config configuration) {
		checkOpen();
		if (!connections.usage().enter()) {
			throw new IllegalStateException("The client was replaced, because its configuration changed or it was removed. "
					+ "Nothing was sent. Get the service again");
		}
		ExtensionSet set = null;
		try {
			set = enter();
			return new Lease(set, set.runtime(configuration));
		} catch (RuntimeException | Error e) {
			if (set != null) {
				set.leave();
			}
			connections.usage().leave();
			throw e;
		}
	}

	/**
	 * Runs a task with the extensions which are available now. They are not released before it is
	 * complete.
	 */
	<T, X extends Exception> T with(Config configuration, Task<T, X> task) throws X {
		Lease lease = enter(configuration);
		try {
			return lease.call(task);
		} finally {
			lease.release();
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

	/** @throws IllegalStateException if the client is closed: nothing would run its asynchronous calls */
	ExecutorService executor() {
		checkOpen();
		return connections.executor();
	}

	Connections connections() {
		return connections;
	}

	boolean isClosed() {
		return closed;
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
