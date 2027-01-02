/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.osgi;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.gecko.sjrws.client.ClientBuilderImpl;
import org.gecko.sjrws.client.ClientImpl;
import org.gecko.sjrws.client.Connections;
import org.gecko.sjrws.client.ExtensionSet;
import org.gecko.sjrws.client.Transports;
import org.gecko.sjrws.client.osgi.ClientExtensions.Candidate;
import org.gecko.sjrws.client.osgi.ClientExtensions.Selection;
import org.gecko.sjrws.client.propertytypes.ClientWhiteboardConstants;
import org.gecko.sjrws.client.runtime.ClientDTO;
import org.gecko.sjrws.client.runtime.ClientExtensionDTO;
import org.gecko.sjrws.client.runtime.ClientFailure;
import org.gecko.sjrws.common.Config;
import org.gecko.sjrws.common.InvalidComponentException;
import org.gecko.sjrws.osgi.WhiteboardService;
import org.gecko.sjrws.osgi.WhiteboardService.Properties;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.Filter;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceFactory;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;

/**
 * Provides the services of one client: a {@link ClientBuilder}, and a {@link Client} which is ready to
 * use. They are only registered while all required extensions are available. All methods except the
 * constructor are called by one thread.
 */
final class NamedClient {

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
	private volatile ClientDefinition definition;
	private Connections connections;
	private final List<ServiceRegistration<?>> registrations = new ArrayList<>(2);
	/** Services which cannot be used, by a snapshot of their properties. */
	private final Map<Properties, Failure> failed = new IdentityHashMap<>();
	private volatile List<Candidate> current = List.of();
	private Failure failure;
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
		try {
			failure = updateExtensions(services);
			String transport = failure == null ? Transports.problem(definition.settings()) : null;
			if (transport != null) {
				failure = new Failure(ClientFailure.TRANSPORT_UNAVAILABLE, transport);
			}
			if (failure == null && registrations.isEmpty()) {
				register();
			}
		} catch (RuntimeException | LinkageError e) {
			// whatever it is, the other clients have nothing to do with it
			failure = new Failure(ClientFailure.VALIDATION_FAILED, "it cannot be set up: " + e, List.of(), e);
			current = List.of();
			replace(null);
		}
		if (failure != null) {
			unregister();
		}
	}

	void remove() {
		unregister();
		replace(null);
		current = List.of();
	}

	ClientDefinition definition() {
		return definition;
	}

	/** Why the client is not available, {@code null} if it is. */
	Failure failure() {
		return failure;
	}

	/** The services which were selected, but cannot be used. */
	Map<Properties, Failure> failed() {
		return failed;
	}

	/** How long to wait for the requests of this client if a service goes away, can be called by any thread. */
	int graceSeconds(WhiteboardService service) {
		ClientDefinition active = definition;
		return active != null && current.stream().anyMatch(c -> c.service() == service) ? active.graceSeconds() : 0;
	}

	ClientDTO toDTO() {
		ClientDTO result = new ClientDTO();
		result.name = definition.name();
		result.serviceId = (Long) registrations.get(0).getReference().getProperty(Constants.SERVICE_ID);
		result.extensionDTOs = current.stream().map(c -> describe(new ClientExtensionDTO(), c.service(), c.properties()))
				.toArray(ClientExtensionDTO[]::new);
		return result;
	}

	static <T extends ClientExtensionDTO> T describe(T dto, WhiteboardService service, Properties properties) {
		dto.name = properties.text(JakartarsWhiteboardConstants.JAKARTA_RS_NAME);
		dto.serviceId = properties.id();
		dto.extensionTypes = ClientExtensions.contracts(service).stream().map(Class::getName).toArray(String[]::new);
		return dto;
	}

	private Failure updateExtensions(Collection<WhiteboardService> services) {
		// a service which could not be used gets another chance when something changes
		failed.clear();
		for (;;) {
			Selection selection = ClientExtensions.select(definition, services, failed.keySet());
			if (!selection.missing().isEmpty()) {
				current = List.of();
				replace(null);
				return missing(selection.missing());
			}
			if (extensions != null && selection.selected().equals(current) || create(selection.selected())) {
				return null;
			}
		}
	}

	private Failure missing(List<Filter> filters) {
		List<String> texts = filters.stream().map(Filter::toString).toList();
		StringBuilder message = new StringBuilder("there is no extension for ").append(String.join(", ", texts));
		failed.forEach((properties, reason) -> {
			if (filters.stream().anyMatch(f -> f.matches(properties.values()))) {
				message.append(". Service ").append(properties.id()).append(" cannot be used: ").append(reason.message());
			}
		});
		return new Failure(ClientFailure.REQUIRED_EXTENSIONS_UNAVAILABLE, message.toString(), texts, null);
	}

	/** @return {@code false} if one of the services cannot be used, it is part of {@link #failed} then */
	private boolean create(List<Candidate> selected) {
		List<Use> uses = new ArrayList<>();
		boolean success = false;
		try {
			success = create(selected, uses);
			return success;
		} finally {
			if (!success) {
				uses.forEach(u -> u.service().giveBack(u.instance()));
			}
		}
	}

	private boolean create(List<Candidate> selected, List<Use> uses) {
		List<ExtensionSet.Extension> instances = new ArrayList<>();
		for (Candidate candidate : selected) {
			Object instance = null;
			Throwable cause = null;
			try {
				instance = candidate.service().acquire();
			} catch (RuntimeException | LinkageError e) {
				cause = e;
			}
			if (instance == null) {
				failed.put(candidate.properties(), new Failure(ClientFailure.SERVICE_NOT_GETTABLE,
						"the service cannot be obtained" + (cause == null ? "" : ": " + cause), List.of(), cause));
				return false;
			}
			uses.add(new Use(candidate.service(), instance));
			instances.add(new ExtensionSet.Extension(instance, ClientExtensions.contracts(candidate.service())));
		}
		ExtensionSet set = new ExtensionSet(instances);
		if (!instances.isEmpty()) {
			try {
				set.validate(new Config(RuntimeType.CLIENT));
			} catch (RuntimeException | LinkageError e) {
				Throwable cause = e instanceof InvalidComponentException ? e.getCause() : e;
				failed.put(selected.get(culprit(instances, e)).properties(),
						new Failure(ClientFailure.VALIDATION_FAILED, "it cannot be set up: " + cause, List.of(), cause));
				return false;
			}
		}
		current = selected;
		replace(set);
		release = () -> uses.forEach(u -> u.service().giveBack(u.instance()));
		return true;
	}

	/**
	 * Finds the service because of which the extensions cannot be set up. If the failure does not tell it, for example
	 * because a feature registers another one that fails, they are set up again with more and more services.
	 */
	private static int culprit(List<ExtensionSet.Extension> instances, Throwable failure) {
		if (failure instanceof InvalidComponentException e) {
			for (int i = 0; i < instances.size(); i++) {
				if (instances.get(i).instance() == e.component()) {
					return i;
				}
			}
		}
		for (int i = 1; i < instances.size(); i++) {
			try {
				new ExtensionSet(instances.subList(0, i)).validate(new Config(RuntimeType.CLIENT));
			} catch (RuntimeException | LinkageError e) {
				return i - 1;
			}
		}
		return instances.size() - 1;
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
		connections = new Connections(definition.settings());
		Hashtable<String, Object> properties = new Hashtable<>(definition.serviceProperties());
		Hashtable<String, Object> builder = new Hashtable<>(properties);
		if (definition.pid() == null) {
			builder.put(ClientWhiteboardConstants.CLIENT_FACTORY_PID, ClientWhiteboardConstants.PID);
		}
		registrations.add(context.registerService(ClientBuilder.class, new Builders(), builder));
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
			// responses which are still read keep them, but one that is never closed must not keep them for ever
			connections.retire(Duration.ofSeconds(definition.graceSeconds()));
			connections = null;
		}
	}
}
