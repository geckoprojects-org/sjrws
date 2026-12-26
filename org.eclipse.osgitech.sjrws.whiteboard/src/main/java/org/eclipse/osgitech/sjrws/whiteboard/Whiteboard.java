/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.whiteboard;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.osgitech.sjrws.osgi.ConfigurationListener;
import org.eclipse.osgitech.sjrws.osgi.ServiceHolder;
import org.eclipse.osgitech.sjrws.osgi.UpdateWorker;
import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Candidate;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Role;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Target;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.osgi.annotation.bundle.Capability;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.util.tracker.ServiceTracker;
import org.osgi.util.tracker.ServiceTrackerCustomizer;

import jakarta.ws.rs.core.Application;

/**
 * The Jakarta RESTful Web Services Whiteboard, chapter 151.
 * <p>
 * Service events only record what changed, the {@link UpdateWorker} brings the applications in line
 * with the services. When a service is unregistered, the
 * event waits until it is no longer in use, but only for a limited time.
 */
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.osgi.service.jakartars.runtime.JakartarsServiceRuntime\"", uses = {
		JakartarsServiceRuntime.class, RuntimeDTO.class })
@Capability(namespace = "osgi.implementation", name = JakartarsWhiteboardConstants.JAKARTA_RS_WHITEBOARD_IMPLEMENTATION, version = JakartarsWhiteboardConstants.JAKARTA_RS_WHITEBOARD_SPECIFICATION_VERSION, attribute = "uses:=\"org.osgi.service.jakartars.whiteboard,jakarta.ws.rs,jakarta.ws.rs.client,jakarta.ws.rs.container,jakarta.ws.rs.core,jakarta.ws.rs.ext,jakarta.ws.rs.sse\"")
final class Whiteboard implements JakartarsServiceRuntime, ServiceTrackerCustomizer<Object, WhiteboardService>, Selection.Inspector {

	private static final Logger LOG = System.getLogger(Whiteboard.class.getName());

	static final String PID = "org.eclipse.osgitech.sjrws.whiteboard";

	private static final String CONFIGURATION_ADMIN = "org.osgi.service.cm.ConfigurationAdmin";

	private static final String FILTER = "(|(&(" + Constants.OBJECTCLASS + "=jakarta.ws.rs.core.Application)("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_BASE + "=*))("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_RESOURCE + "=true)(" + JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION
			+ "=true))";

	private record State(Selection selection, List<Deployment> deployments) {
	}

	private final BundleContext bundleContext;
	private final UpdateWorker worker = new UpdateWorker("sjrws-whiteboard", this::update);
	private final Set<WhiteboardService> holders = ConcurrentHashMap.newKeySet();
	private final Set<Deployment> retired = ConcurrentHashMap.newKeySet();
	private ServiceTracker<Object, WhiteboardService> services;
	private ServiceHolder<ServerTransport> transports;
	private ServiceRegistration<?> configuration;

	/** What is wanted, written by events. */
	private volatile ServerTransport wantedTransport;
	private volatile Settings wantedSettings;
	private volatile boolean closing;

	/** Everything below is only changed by the worker. */
	private volatile State state;
	private final Map<WhiteboardService.Properties, Integer> failures = new IdentityHashMap<>();
	private volatile Server server;
	private volatile ServiceRegistration<JakartarsServiceRuntime> registration;
	private Map<String, Object> runtimeProperties = Map.of();
	private long changeCount;

	Whiteboard(BundleContext bundleContext) {
		this.bundleContext = bundleContext;
	}

	void start() {
		configuration = ConfigurationListener.register(bundleContext, PID, this::configure);
		if (configuration == null || bundleContext.getServiceReference(CONFIGURATION_ADMIN) == null) {
			// otherwise it reports soon whether there is a configuration, so the server is not started twice
			configure(null);
		}
		transports = new ServiceHolder<>(bundleContext, ServerTransport.class, this::setTransports);
		transports.open();
		try {
			services = new ServiceTracker<>(bundleContext, bundleContext.createFilter(FILTER), this);
		} catch (InvalidSyntaxException e) {
			throw new IllegalStateException(e);
		}
		services.open();
	}

	/** Leaves nothing behind: no port, no thread, no service in use. */
	void stop() {
		closing = true;
		worker.await(worker.schedule(), graceSeconds() * 2L);
		services.close();
		transports.close();
		// services which are still in use by a request that does not end are returned by the framework
	}

	private int graceSeconds() {
		Settings current = wantedSettings;
		return current == null ? 5 : current.options().shutdownTimeout();
	}

	// ---- events ----

	/**
	 * The server is only started if somebody wants it: there must be a configuration, which can be
	 * empty, or at least the port as a framework property.
	 *
	 * @param properties {@code null} if there is no configuration
	 * @throws IllegalArgumentException if a value is not valid, then nothing changes
	 */
	private void configure(Map<String, Object> properties) {
		if (properties == null && bundleContext.getProperty(ServerOptions.PORT) == null) {
			LOG.log(Level.INFO, "There is no configuration for {0}, the server is not started", PID);
			wantedSettings = null;
		} else {
			wantedSettings = Settings.of(properties == null ? Map.of() : properties, bundleContext::getProperty);
		}
		worker.schedule();
	}

	private void setTransports(List<ServerTransport> available) {
		wantedTransport = available.isEmpty() ? null : available.get(0);
		CompletableFuture<Void> pass = worker.schedule();
		Server current = server;
		if (current != null && available.stream().noneMatch(current::uses)) {
			// the transport must not be used after this event
			worker.await(pass, graceSeconds() * 2L);
		}
	}

	@Override
	public WhiteboardService addingService(ServiceReference<Object> reference) {
		WhiteboardService holder = new WhiteboardService(bundleContext, reference);
		holders.add(holder);
		worker.schedule();
		return holder;
	}

	@Override
	public void modifiedService(ServiceReference<Object> reference, WhiteboardService holder) {
		holder.update();
		worker.schedule();
	}

	@Override
	public void removedService(ServiceReference<Object> reference, WhiteboardService holder) {
		// from now on requests do not get the service any more
		holder.setGone();
		holders.remove(holder);
		CompletableFuture<Void> pass = worker.schedule();
		worker.await(CompletableFuture.allOf(pass, holder.unused()), graceSeconds());
	}

	// ---- worker ----

	private void update() {
		if (closing) {
			shutDown(true);
			return;
		}
		updateServer();
		if (server == null) {
			return;
		}
		State previous = state;
		State current = deploy(previous == null ? List.of() : previous.deployments());
		server.setApplications(current.deployments().stream().map(Deployment::handler).toList());
		state = current;
		if (previous != null) {
			retire(previous.deployments().stream().filter(d -> !current.deployments().contains(d)).toList());
		}
		current.deployments().forEach(Deployment::disconnectGone);
		retired.forEach(Deployment::disconnectGone);
		retain(current);
		if (registration == null || previous == null || !previous.selection().isSame(current.selection())) {
			publish();
		}
	}

	/** A service can select the whiteboard by its service id, which is not known before. */
	private void addFrameworkProperties(ServiceReference<?> reference) {
		Map<String, Object> all = new HashMap<>(runtimeProperties);
		for (String key : List.of(Constants.SERVICE_ID, Constants.SERVICE_BUNDLEID, Constants.SERVICE_SCOPE, Constants.OBJECTCLASS)) {
			all.put(key, reference.getProperty(key));
		}
		runtimeProperties = all;
		if (holders.stream().anyMatch(h -> h.properties().text(JakartarsWhiteboardConstants.JAKARTA_RS_WHITEBOARD_TARGET) != null)) {
			worker.schedule();
		}
	}

	private void retire(Collection<Deployment> deployments) {
		for (Deployment deployment : deployments) {
			retired.add(deployment);
			deployment.retire(() -> retired.remove(deployment));
		}
	}

	/** Holds one instance of the services which are used by the applications, and returns the others. */
	private void retain(State current) {
		Set<WhiteboardService> used = new HashSet<>();
		for (Deployment deployment : current.deployments()) {
			deployment.target.resources.forEach(r -> used.add(r.holder));
		}
		for (WhiteboardService holder : holders) {
			if (!used.contains(holder)) {
				holder.drop();
			}
		}
	}

	/** Creates the missing deployments. Starts again without a service that turns out not to work. */
	private State deploy(List<Deployment> existing) {
		Set<WhiteboardService.Properties> known = Collections.newSetFromMap(new IdentityHashMap<>());
		holders.forEach(h -> known.add(h.properties()));
		failures.keySet().retainAll(known);
		// maybe it works now
		failures.values().removeIf(f -> f == DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE);
		List<Deployment> created = new ArrayList<>();
		for (;;) {
			Selection selection = new Selection(holders, runtimeProperties, this);
			List<Deployment> result = new ArrayList<>(selection.targets.size());
			Candidate failed = null;
			for (Target target : selection.targets) {
				List<Object> key = target.key();
				Deployment deployment = find(key, existing);
				if (deployment == null) {
					deployment = find(key, created);
				}
				if (deployment == null) {
					try {
						deployment = Deployment.create(target, server.context());
						created.add(deployment);
					} catch (Deployment.Failure e) {
						failed = e.candidate;
						fail(failed, e.reason, e.getCause());
						break;
					}
				}
				result.add(deployment);
			}
			if (failed == null) {
				created.removeAll(result);
				// these were created before a service failed, no request has ever seen them
				created.forEach(d -> d.retire(() -> {
				}));
				return new State(selection, result);
			}
		}
	}

	private static Deployment find(List<Object> key, List<Deployment> deployments) {
		for (Deployment deployment : deployments) {
			if (deployment.key.equals(key)) {
				return deployment;
			}
		}
		return null;
	}

	private void fail(Candidate candidate, int reason, Throwable cause) {
		if (candidate.holder == null) {
			throw new IllegalStateException("The default application cannot be created", cause);
		}
		if (!candidate.holder.gone()) {
			LOG.log(Level.WARNING, "The service " + candidate.properties.id() + " cannot be used", cause);
		}
		failures.put(candidate.properties, reason);
	}

	@Override
	public int failure(Candidate candidate) {
		Integer known = failures.get(candidate.properties);
		if (known != null) {
			return known;
		}
		if (candidate.role == Role.EXTENSION) {
			return -1;
		}
		try {
			if (candidate.holder.type() != null) {
				return -1;
			}
			fail(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, null);
		} catch (RuntimeException e) {
			fail(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, e);
		}
		return DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE;
	}

	@Override
	public String base(Candidate application) {
		String base = ApplicationHandler.normalizeBase(
				String.valueOf(application.properties.values().get(JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_BASE)));
		return application.failed() ? base
				: base + ApplicationHandler.applicationPath(application.holder.type().asSubclass(Application.class));
	}

	/** Starts or stops the server if the transport or the configuration changed. */
	private void updateServer() {
		Settings newSettings = wantedSettings;
		ServerTransport newTransport = wantedTransport;
		if (server != null && server.isCurrent(newTransport, newSettings)) {
			return;
		}
		if (server != null) {
			// the runtime service stays if only the configuration changes
			shutDown(newSettings == null || !server.uses(newTransport));
		}
		if (newTransport == null || newSettings == null) {
			return;
		}
		try {
			server = Server.start(newTransport, newSettings);
			runtimeProperties = server.runtimeProperties();
			if (registration != null) {
				addFrameworkProperties(registration.getReference());
			}
		} catch (IOException | RuntimeException e) {
			LOG.log(Level.ERROR, "The server cannot be started at " + newSettings.options(), e);
			unregister();
		}
	}

	/** Removes everything that can be reached by a request, in the opposite order of its creation. */
	private void shutDown(boolean unregister) {
		if (unregister) {
			unregister();
		}
		State previous = state;
		if (previous != null) {
			// otherwise open streams would use up the whole time the server has to stop
			previous.deployments().forEach(Deployment::disconnectAll);
			retired.forEach(Deployment::disconnectAll);
		}
		if (server != null) {
			server.stop();
			server = null;
		}
		if (previous != null) {
			retire(previous.deployments());
			state = null;
		}
		holders.forEach(WhiteboardService::drop);
	}

	private void unregister() {
		ServiceRegistration<JakartarsServiceRuntime> previous = registration;
		registration = null;
		if (previous != null) {
			try {
				previous.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
			}
		}
	}

	/** Tells everybody about the change. */
	private void publish() {
		// the framework sets its own properties and ignores the values here
		Hashtable<String, Object> properties = new Hashtable<>(runtimeProperties);
		properties.put(Constants.SERVICE_CHANGECOUNT, ++changeCount);
		if (registration == null) {
			registration = bundleContext.registerService(JakartarsServiceRuntime.class, this, properties);
			addFrameworkProperties(registration.getReference());
		} else {
			registration.setProperties(properties);
		}
	}

	@Override
	public RuntimeDTO getRuntimeDTO() {
		State current = state;
		ServiceRegistration<JakartarsServiceRuntime> own = registration;
		if (current == null || own == null) {
			throw new IllegalStateException("The whiteboard is not active");
		}
		return Dtos.runtime(own.getReference(), current.selection(), current.deployments());
	}
}
