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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.osgitech.sjrws.client.Transports;
import org.eclipse.osgitech.sjrws.client.propertytypes.ClientWhiteboardConstants;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.eclipse.osgitech.sjrws.osgi.UpdateWorker;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.osgi.annotation.bundle.Capability;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.AnyService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.jakartars.client.SseEventSourceFactory;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.ext.RuntimeDelegate;

/**
 * Creates clients from configurations and adds the extensions which are registered as services. The
 * clients are registered here and not by components, because a client is only available if there are
 * all extensions it requires.
 */
@Component(service = ClientWhiteboard.class, immediate = true)
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"jakarta.ws.rs.client.ClientBuilder\"", uses = {
		ClientBuilder.class, SseEventSourceFactory.class })
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"jakarta.ws.rs.client.Client\"", uses = Client.class)
public final class ClientWhiteboard {

	private static final Logger LOG = System.getLogger(ClientWhiteboard.class.getName());

	private static final String FILTER = "(|(" + ClientWhiteboardConstants.CLIENT_SELECT + "=*)("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION + "=true))";

	/** Cannot be configured, so it is there from the start and never replaced. */
	private static final ClientDefinition DEFAULT = ClientDefinition.of(ClientWhiteboardConstants.DEFAULT_CLIENT, Map.of());

	/** How long a service event waits for requests which use the service. */
	private static final int GRACE_SECONDS = 5;

	private final BundleContext context;
	private final UpdateWorker worker = new UpdateWorker("sjrws-client-whiteboard", this::update);
	private final Map<ServiceReference<?>, WhiteboardService> services = new ConcurrentHashMap<>();
	/** Guarded by this. */
	private final Map<ServiceReference<ClientTransport>, ClientTransport> transports = new HashMap<>();
	private final Map<String, Map<String, Object>> configurations = new ConcurrentHashMap<>();
	private volatile boolean started;
	private volatile boolean closing;

	/** Only used by the worker. */
	private final Map<String, NamedClient> clients = new HashMap<>();

	/** @param delegate not used here, but the API needs it */
	@Activate
	public ClientWhiteboard(BundleContext context, @Reference RuntimeDelegate delegate) {
		this.context = context;
		Transports.set(List.of());
	}

	/** Called when all services which already exist are bound, so they are handled by one update. */
	@Activate
	void start() {
		started = true;
		// the default client is available as soon as the component is active
		worker.await(worker.schedule(), GRACE_SECONDS);
	}

	@Deactivate
	void stop() {
		closing = true;
		worker.await(worker.schedule(), GRACE_SECONDS);
		Transports.set(null);
	}

	private CompletableFuture<Void> schedule() {
		return started ? worker.schedule() : CompletableFuture.completedFuture(null);
	}

	/** @param properties {@code null} if the configuration was deleted */
	void configure(String pid, Map<String, Object> properties) {
		if (properties == null) {
			configurations.remove(pid);
		} else {
			configurations.put(pid, properties);
		}
		schedule();
	}

	@Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
	synchronized void bindTransport(ServiceReference<ClientTransport> reference, ClientTransport transport) {
		transports.put(reference, transport);
		publishTransports();
	}

	synchronized void unbindTransport(ServiceReference<ClientTransport> reference) {
		transports.remove(reference);
		if (!closing) {
			publishTransports();
		}
	}

	/** Best one first. Sorted each time, because the ranking of a service can change. */
	private void publishTransports() {
		Transports.set(transports.entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator.reverseOrder()))
				.map(Map.Entry::getValue).toList());
	}

	@Reference(service = AnyService.class, target = FILTER, cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
	void bindService(ServiceReference<Object> reference) {
		services.put(reference, new WhiteboardService(context, reference));
		schedule();
	}

	void updatedService(ServiceReference<Object> reference) {
		WhiteboardService service = services.get(reference);
		if (service != null) {
			service.update();
			schedule();
		}
	}

	void unbindService(ServiceReference<Object> reference) {
		WhiteboardService service = services.remove(reference);
		if (service != null) {
			service.setGone();
			worker.await(CompletableFuture.allOf(schedule(), service.unused()), GRACE_SECONDS);
		}
	}

	private void update() {
		Map<String, ClientDefinition> wanted = closing ? Map.of() : definitions();
		clients.entrySet().removeIf(e -> {
			boolean remove = !wanted.containsKey(e.getKey());
			if (remove) {
				e.getValue().remove();
			}
			return remove;
		});
		wanted.forEach((name, definition) -> {
			try {
				clients.computeIfAbsent(name, n -> new NamedClient(context)).update(definition, services.values());
			} catch (RuntimeException e) {
				LOG.log(Level.ERROR, "The client " + name + " could not be updated", e);
			}
		});
	}

	private Map<String, ClientDefinition> definitions() {
		Map<String, ClientDefinition> result = new HashMap<>();
		result.put(ClientWhiteboardConstants.DEFAULT_CLIENT, DEFAULT);
		// sorted, so that it does not depend on chance which one gets a name
		new TreeMap<>(configurations).forEach((pid, configuration) -> {
			String name = ClientDefinition.name(pid, configuration);
			try {
				if (result.putIfAbsent(name, ClientDefinition.of(name, configuration)) != null) {
					LOG.log(Level.ERROR, "The name {0} is already used by another client, {1} is ignored", name, pid);
				}
			} catch (IllegalArgumentException e) {
				LOG.log(Level.ERROR, "The configuration " + pid + " is not valid", e);
			}
		});
		return result;
	}
}
