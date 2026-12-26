/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import java.util.Iterator;
import java.util.ServiceLoader;
import java.util.concurrent.CompletionStage;

import org.eclipse.osgitech.sjrws.spi.ServerProvider;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;

import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.Variant.VariantListBuilder;
import jakarta.ws.rs.ext.RuntimeDelegate;

/**
 * Entry point of the Jakarta REST API to this implementation.
 * <p>
 * The API searches it with the service loader, which does not work across bundles. So in OSGi it is a
 * component which hands itself to the API, and a service: a component which references it can use the
 * API from its activation on.
 */
@Component(service = RuntimeDelegate.class, immediate = true)
public final class SjrwsRuntimeDelegate extends RuntimeDelegate {

	private static volatile ServerProvider server;

	/** Used in OSGi, where the service loader does not see other bundles. */
	public static void setServerProvider(ServerProvider provider) {
		server = provider;
	}

	@Activate
	void activate() {
		setInstance(this);
	}

	@Deactivate
	void deactivate() {
		if (getInstance() == this) {
			setInstance(null);
		}
	}

	private static ServerProvider server() {
		ServerProvider current = server;
		if (current == null) {
			Iterator<ServerProvider> found = ServiceLoader
					.load(ServerProvider.class, SjrwsRuntimeDelegate.class.getClassLoader()).iterator();
			if (!found.hasNext()) {
				throw new UnsupportedOperationException("There is no server on the class path");
			}
			current = found.next();
			server = current;
		}
		return current;
	}

	@Override
	public UriBuilder createUriBuilder() {
		return new UriBuilderImpl();
	}

	@Override
	public ResponseBuilder createResponseBuilder() {
		return new ResponseBuilderImpl();
	}

	@Override
	public VariantListBuilder createVariantListBuilder() {
		return new Variants.ListBuilder();
	}

	@Override
	public Link.Builder createLinkBuilder() {
		return new LinkImpl.LinkBuilderImpl();
	}

	@Override
	public EntityPart.Builder createEntityPartBuilder(String name) {
		return new EntityPartImpl.Builder(name);
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> HeaderDelegate<T> createHeaderDelegate(Class<T> type) {
		if (type == null) {
			throw new IllegalArgumentException("Type must not be null");
		}
		return (HeaderDelegate<T>) HeaderDelegates.find(type);
	}

	@Override
	public <T> T createEndpoint(Application application, Class<T> endpointType) {
		if (application == null || endpointType == null) {
			throw new IllegalArgumentException("Application and endpoint type must not be null");
		}
		return server().createEndpoint(application, endpointType);
	}

	@Override
	public SeBootstrap.Configuration.Builder createConfigurationBuilder() {
		return new BootstrapConfiguration.Builder();
	}

	@Override
	public CompletionStage<SeBootstrap.Instance> bootstrap(Application application, SeBootstrap.Configuration configuration) {
		return server().bootstrap(application, configuration);
	}

	@Override
	public CompletionStage<SeBootstrap.Instance> bootstrap(Class<? extends Application> application,
			SeBootstrap.Configuration configuration) {
		return server().bootstrap(application, configuration);
	}
}
