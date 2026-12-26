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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.ContextLookup;
import org.eclipse.osgitech.sjrws.common.Injector;
import org.eclipse.osgitech.sjrws.common.ProviderRegistry;

import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.ClientResponseFilter;
import jakarta.ws.rs.client.RxInvokerProvider;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.ext.Providers;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.WriterInterceptor;

/** The instantiated and sorted components of a configuration. */
final class ClientRuntime implements ContextLookup {

	private final Config config;
	private final Injector injector = new Injector(this);
	private final ProviderRegistry providers;
	private final List<ClientRequestFilter> requestFilters;
	private final List<ClientResponseFilter> responseFilters;
	private final List<ReaderInterceptor> readerInterceptors;
	private final List<WriterInterceptor> writerInterceptors;

	@SuppressWarnings("rawtypes")
	private final List<RxInvokerProvider> rxInvokerProviders;

	ClientRuntime(Config source, List<ExtensionSet.Extension> extensions) {
		// must not refer to the version of the source, see ExtensionSet
		config = source.detached();
		extensions.forEach(e -> config.registerService(e.instance(), e.contracts()));
		config.configureFeatures(injector);
		providers = new ProviderRegistry(config, injector);
		requestFilters = instances(ClientRequestFilter.class, false);
		responseFilters = instances(ClientResponseFilter.class, true);
		readerInterceptors = instances(ReaderInterceptor.class, false);
		writerInterceptors = instances(WriterInterceptor.class, false);
		rxInvokerProviders = instances(RxInvokerProvider.class, false);
	}

	private <T> List<T> instances(Class<T> contract, boolean descending) {
		List<Config.Registration> found = new ArrayList<>();
		for (Config.Registration registration : config.registrations()) {
			if (registration.contracts().containsKey(contract)) {
				found.add(registration);
			}
		}
		Comparator<Config.Registration> order = Comparator.comparingInt(r -> r.contracts().get(contract));
		found.sort(descending ? order.reversed() : order);
		return found.stream().map(r -> contract.cast(config.instance(r, injector))).toList();
	}

	@Override
	public Object lookup(Class<?> type) {
		if (type == Providers.class) {
			return providers;
		}
		return type == Configuration.class ? config : null;
	}

	Config config() {
		return config;
	}

	ProviderRegistry providers() {
		return providers;
	}

	List<ClientRequestFilter> requestFilters() {
		return requestFilters;
	}

	List<ClientResponseFilter> responseFilters() {
		return responseFilters;
	}

	List<ReaderInterceptor> readerInterceptors() {
		return readerInterceptors;
	}

	List<WriterInterceptor> writerInterceptors() {
		return writerInterceptors;
	}

	@SuppressWarnings("rawtypes")
	List<RxInvokerProvider> rxInvokerProviders() {
		return rxInvokerProviders;
	}
}
