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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.TimeUnit;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.osgitech.sjrws.client.Transports;
import org.eclipse.osgitech.sjrws.client.propertytypes.ClientWhiteboardConstants;
import org.eclipse.osgitech.sjrws.client.runtime.ClientFailure;
import org.eclipse.osgitech.sjrws.client.runtime.FailedClientDTO;
import org.eclipse.osgitech.sjrws.client.runtime.FailedClientExtensionDTO;
import org.eclipse.osgitech.sjrws.client.runtime.JakartarsClientRuntime;
import org.eclipse.osgitech.sjrws.client.transport.ClientTransport;
import org.eclipse.osgitech.sjrws.osgi.UpdateWorker;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.osgi.annotation.bundle.Capability;
import org.osgi.annotation.bundle.Requirement;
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
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.eclipse.osgitech.sjrws.client.runtime.JakartarsClientRuntime\"", uses = JakartarsClientRuntime.class)
@Requirement(namespace = "osgi.service", filter = "(objectClass=org.eclipse.osgitech.sjrws.client.transport.ClientTransport)", effective = "active")
public final class ClientWhiteboard {

	private static final Logger LOG = System.getLogger(ClientWhiteboard.class.getName());

	private static final String FILTER = "(|(" + ClientWhiteboardConstants.CLIENT_SELECT + "=*)("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION + "=true))";

	/** Cannot be configured, so it is there from the start and never replaced. */
	private static final ClientDefinition DEFAULT = ClientDefinition.of(null, Map.of());

	/** How long an event waits until the clients are updated. */
	private static final int UPDATE_SECONDS = 5;

	private final BundleContext context;
	private final UpdateWorker worker = new UpdateWorker("sjrws-client-whiteboard", this::update);
	private final Map<ServiceReference<?>, WhiteboardService> services = new ConcurrentHashMap<>();
	/** Guarded by this. */
	private final Map<ServiceReference<ClientTransport>, ClientTransport> transports = new HashMap<>();
	private final Map<String, Map<String, Object>> configurations = new ConcurrentHashMap<>();
	private volatile boolean started;
	private volatile boolean closing;

	/** Only changed by the worker. */
	private final Map<String, NamedClient> clients = new ConcurrentHashMap<>();

	/** Only used by the worker, by the PID. */
	private final Map<String, FailedClientDTO> invalid = new TreeMap<>();
	/** The failures which are in the log. Only used by the worker. */
	private Map<String, Failure> reported = Map.of();
	/** Bundles with a transport are often started after this one, which is no reason for a warning. */
	private static final long TRANSPORT_GRACE = TimeUnit.SECONDS.toNanos(10);
	private volatile long startedAt;
	/** Only used by the worker. */
	private boolean recheckPlanned;
	private ClientRuntime runtime;

	/** @param delegate not used here, but the API needs it */
	@Activate
	public ClientWhiteboard(BundleContext context, @Reference RuntimeDelegate delegate) {
		this.context = context;
		Transports.set(List.of());
	}

	/** Called when all services which already exist are bound, so they are handled by one update. */
	@Activate
	void start() {
		startedAt = System.nanoTime();
		started = true;
		// the default client is available as soon as the component is active
		worker.await(worker.schedule(), UPDATE_SECONDS);
	}

	@Deactivate
	void stop() {
		closing = true;
		worker.await(worker.schedule(), UPDATE_SECONDS);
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
		schedule();
	}

	synchronized void unbindTransport(ServiceReference<ClientTransport> reference) {
		transports.remove(reference);
		if (!closing) {
			publishTransports();
			schedule();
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
			int grace = clients.values().stream().mapToInt(c -> c.graceSeconds(service)).max().orElse(0);
			service.setGone();
			worker.await(schedule(), UPDATE_SECONDS);
			if (grace > 0) {
				worker.await(service.unused(), grace);
			}
		}
	}

	private void update() {
		Map<String, Failure> failures = new TreeMap<>();
		invalid.clear();
		Map<String, ClientDefinition> wanted = closing ? Map.of() : definitions(failures);
		clients.entrySet().removeIf(e -> {
			boolean remove = !wanted.containsKey(e.getKey());
			if (remove) {
				e.getValue().remove();
			}
			return remove;
		});
		wanted.forEach((name, definition) -> clients.computeIfAbsent(name, n -> new NamedClient(context)).update(definition,
				services.values()));
		if (closing) {
			if (runtime != null) {
				runtime.close();
			}
			return;
		}
		List<FailedClientDTO> failedClients = new ArrayList<>(invalid.values());
		for (NamedClient client : clients.values()) {
			if (client.failure() != null) {
				ClientDefinition definition = client.definition();
				failures.put(definition.toString(), client.failure());
				failedClients.add(failed(definition.name(), definition.pid(), client.failure()));
			}
		}
		List<FailedClientExtensionDTO> failedExtensions = failedExtensions(wanted.values(), failures);
		report(failures);
		if (runtime == null) {
			runtime = new ClientRuntime(context);
		}
		runtime.publish(clients.values().stream().filter(c -> c.failure() == null).map(NamedClient::toDTO).toList(), failedClients,
				failedExtensions);
	}

	private List<FailedClientExtensionDTO> failedExtensions(Collection<ClientDefinition> definitions, Map<String, Failure> failures) {
		List<FailedClientExtensionDTO> result = new ArrayList<>();
		for (WhiteboardService service : services.values()) {
			Failure failure = service.gone() ? null : ClientExtensions.problem(service, definitions);
			if (failure == null) {
				failure = clients.values().stream().map(c -> c.failed().get(service.properties())).filter(Objects::nonNull)
						.findFirst().orElse(null);
			}
			if (failure != null) {
				failures.put("extension (" + service + ')', failure);
				FailedClientExtensionDTO dto = NamedClient.describe(new FailedClientExtensionDTO(), service, service.properties());
				dto.failureReason = failure.reason();
				dto.message = failure.message();
				result.add(dto);
			}
		}
		return result;
	}

	private static FailedClientDTO failed(String name, String pid, Failure failure) {
		FailedClientDTO result = new FailedClientDTO();
		result.name = name;
		result.pid = pid;
		result.failureReason = failure.reason();
		result.message = failure.message();
		result.unsatisfiedFilters = failure.filters().toArray(String[]::new);
		return result;
	}

	/** Logs what does not work since the last update, and what works again. */
	private void report(Map<String, Failure> found) {
		Map<String, Failure> failures = new HashMap<>(found);
		if (System.nanoTime() - startedAt < TRANSPORT_GRACE
				&& failures.values().removeIf(f -> f.reason() == ClientFailure.TRANSPORT_UNAVAILABLE) && !recheckPlanned) {
			// said later, and only if it is still true
			recheckPlanned = true;
			Thread.ofVirtual().name("sjrws-client-transport-check").start(() -> {
				LockSupport.parkNanos(TRANSPORT_GRACE);
				if (!closing) {
					schedule();
				}
			});
		}
		failures.forEach((subject, failure) -> {
			if (!failure.isSame(reported.get(subject))) {
				LOG.log(failure.isTemporary() ? Level.INFO : Level.WARNING,
						"The " + subject + " is not available: " + failure.message(), failure.cause());
			}
		});
		for (String subject : reported.keySet()) {
			if (!failures.containsKey(subject)) {
				LOG.log(Level.INFO, "The problem with the {0} is solved", subject);
			}
		}
		reported = failures;
	}

	private Map<String, ClientDefinition> definitions(Map<String, Failure> failures) {
		Map<String, ClientDefinition> result = new HashMap<>();
		result.put(ClientWhiteboardConstants.DEFAULT_CLIENT, DEFAULT);
		// sorted, so that it does not depend on chance which one gets a name
		new TreeMap<>(configurations).forEach((pid, configuration) -> {
			String name = ClientDefinition.name(pid, configuration);
			Failure failure = null;
			try {
				ClientDefinition other = result.putIfAbsent(name, ClientDefinition.of(pid, configuration));
				if (other != null) {
					failure = new Failure(ClientFailure.DUPLICATE_NAME, "its name is already used by the " + other);
				}
			} catch (IllegalArgumentException e) {
				failure = new Failure(ClientFailure.VALIDATION_FAILED, e.getMessage(), List.of(), e.getCause());
			}
			if (failure != null) {
				failures.put("client \"" + name + "\" (" + pid + ')', failure);
				invalid.put(pid, failed(name, pid, failure));
			}
		});
		return result;
	}
}
