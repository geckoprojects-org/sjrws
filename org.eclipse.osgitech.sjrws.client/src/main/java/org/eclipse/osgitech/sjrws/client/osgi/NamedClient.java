/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.osgi;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.eclipse.osgitech.sjrws.client.ClientBuilderImpl;
import org.eclipse.osgitech.sjrws.client.ClientImpl;
import org.eclipse.osgitech.sjrws.client.Connections;
import org.eclipse.osgitech.sjrws.client.ExtensionSet;
import org.eclipse.osgitech.sjrws.client.osgi.ClientExtensions.Candidate;
import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.InvalidComponentException;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService.Properties;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceFactory;
import org.osgi.framework.ServiceRegistration;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.core.Feature;

/**
 * Provides the services of one client: a {@link ClientBuilder}, and a {@link Client} which is ready to
 * use. They are only registered while all required extensions are available. All methods except the
 * constructor are called by one thread.
 */
final class NamedClient {

	private static final Logger LOG = System.getLogger(NamedClient.class.getName());

	private final class Builders implements PrototypeServiceFactory<ClientBuilder> {

		private final ClientDefinition published = definition;

		@Override
		public ClientBuilder getService(Bundle bundle, ServiceRegistration<ClientBuilder> registration) {
			return new ClientBuilderImpl(published.settings(), NamedClient.this::extensions)
					.register(PromiseRxInvokerProvider.class);
		}

		@Override
		public void ungetService(Bundle bundle, ServiceRegistration<ClientBuilder> registration, ClientBuilder service) {
			// clients are closed by those who created them
		}
	}

	/** Each bundle can configure and close its client without a surprise for others. The connections are shared. */
	private final class Clients implements ServiceFactory<Client> {

		private final Connections shared = connections;

		@Override
		public Client getService(Bundle bundle, ServiceRegistration<Client> registration) {
			return new ClientImpl(new Config(RuntimeType.CLIENT), shared, true, NamedClient.this::extensions)
					.register(PromiseRxInvokerProvider.class);
		}

		@Override
		public void ungetService(Bundle bundle, ServiceRegistration<Client> registration, Client service) {
			service.close();
		}
	}

	private record Use(WhiteboardService service, Object instance) {
	}

	private final BundleContext context;
	private ClientDefinition definition;
	private Connections connections;
	private final List<ServiceRegistration<?>> registrations = new ArrayList<>(2);
	private final Set<Properties> failed = Collections.newSetFromMap(new IdentityHashMap<>());
	private List<Candidate> current;
	private volatile ExtensionSet extensions;

	NamedClient(BundleContext context) {
		this.context = context;
	}

	private ExtensionSet extensions() {
		return extensions;
	}

	/** Brings the client in line with its configuration and the available services. */
	void update(ClientDefinition wanted, Collection<WhiteboardService> services) {
		if (wanted != definition && !wanted.equals(definition)) {
			unregister();
			definition = wanted;
		}
		updateExtensions(services);
		if (extensions == null) {
			unregister();
		} else if (registrations.isEmpty()) {
			register();
		}
	}

	void remove() {
		unregister();
		replace(null);
		current = null;
	}

	private void updateExtensions(Collection<WhiteboardService> services) {
		// a service which could not be used gets another chance when something changes
		failed.clear();
		for (;;) {
			List<Candidate> selected = ClientExtensions.select(definition, services, failed);
			if (extensions != null && selected != null && selected.equals(current)) {
				return;
			}
			if (selected == null) {
				if (extensions != null || current == null) {
					LOG.log(Level.INFO, "{0} waits for the extensions it requires", definition);
				}
				current = List.of();
				replace(null);
				return;
			}
			Properties problem = create(selected);
			if (problem == null) {
				current = selected;
				return;
			}
			failed.add(problem);
		}
	}

	/** @return the service which prevents the creation, {@code null} if it was successful */
	private Properties create(List<Candidate> selected) {
		List<Use> uses = new ArrayList<>();
		List<ExtensionSet.Extension> instances = new ArrayList<>();
		Properties problem = null;
		boolean validate = false;
		for (Candidate candidate : selected) {
			Object instance = candidate.service().acquire();
			if (instance == null) {
				problem = candidate.properties();
				break;
			}
			uses.add(new Use(candidate.service(), instance));
			List<Class<?>> contracts = ClientExtensions.contracts(candidate.service());
			validate |= contracts.contains(Feature.class);
			instances.add(new ExtensionSet.Extension(instance, contracts));
		}
		ExtensionSet set = new ExtensionSet(instances);
		if (problem == null && validate) {
			try {
				set.validate(new Config(RuntimeType.CLIENT));
			} catch (InvalidComponentException e) {
				for (int i = 0; i < instances.size(); i++) {
					if (instances.get(i).instance() == e.component()) {
						problem = selected.get(i).properties();
						LOG.log(Level.WARNING, "The extension " + problem.id() + " cannot be used by " + definition, e.getCause());
					}
				}
				if (problem == null) {
					// a feature which was registered by another one
					uses.forEach(u -> u.service().giveBack(u.instance()));
					throw e;
				}
			}
		}
		if (problem != null) {
			uses.forEach(u -> u.service().giveBack(u.instance()));
			return problem;
		}
		replace(set);
		release = () -> uses.forEach(u -> u.service().giveBack(u.instance()));
		return null;
	}

	/** Returns the services of {@link #extensions}. */
	private Runnable release;

	private void replace(ExtensionSet set) {
		ExtensionSet previous = extensions;
		extensions = set;
		if (previous != null) {
			previous.retire(release);
		}
	}

	private void register() {
		try {
			connections = new Connections(definition.settings());
		} catch (IllegalArgumentException e) {
			LOG.log(Level.ERROR, definition + " has invalid settings and is not available", e);
			return;
		}
		Hashtable<String, Object> properties = new Hashtable<>(definition.serviceProperties());
		registrations.add(context.registerService(ClientBuilder.class, new Builders(), properties));
		registrations.add(context.registerService(Client.class, new Clients(), properties));
	}

	private void unregister() {
		for (ServiceRegistration<?> registration : registrations) {
			try {
				registration.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
			}
		}
		registrations.clear();
		if (connections != null) {
			connections.retire();
			connections = null;
		}
	}
}
