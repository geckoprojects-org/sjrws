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

import org.eclipse.osgitech.sjrws.osgi.UpdateWorker;
import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.transport.ServerTransport;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Candidate;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Failure;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Role;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Target;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.osgi.annotation.bundle.Capability;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.AnyService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.component.annotations.ReferencePolicyOption;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.ext.RuntimeDelegate;

/**
 * The Jakarta RESTful Web Services Whiteboard, chapter 151.
 * <p>
 * Service events only record what changed, the {@link UpdateWorker} brings the applications in line
 * with the services. When a service is unregistered, the
 * event waits until it is no longer in use, but only for a limited time.
 * <p>
 * It only exists if there is a configuration, which can be empty, and a transport. The runtime
 * service is registered here and not by the component, because it needs a running server.
 */
@Component(service = {}, immediate = true, configurationPid = Whiteboard.PID, configurationPolicy = ConfigurationPolicy.REQUIRE)
@Capability(namespace = "osgi.service", attribute = "objectClass:List<String>=\"org.osgi.service.jakartars.runtime.JakartarsServiceRuntime\"", uses = {
		JakartarsServiceRuntime.class, RuntimeDTO.class })
@Capability(namespace = "osgi.implementation", name = JakartarsWhiteboardConstants.JAKARTA_RS_WHITEBOARD_IMPLEMENTATION, version = JakartarsWhiteboardConstants.JAKARTA_RS_WHITEBOARD_SPECIFICATION_VERSION, attribute = "uses:=\"org.osgi.service.jakartars.whiteboard,jakarta.ws.rs,jakarta.ws.rs.client,jakarta.ws.rs.container,jakarta.ws.rs.core,jakarta.ws.rs.ext,jakarta.ws.rs.sse\"")
public final class Whiteboard implements JakartarsServiceRuntime, Selection.Inspector {

	private static final Logger LOG = System.getLogger(Whiteboard.class.getName());

	static final String PID = "org.eclipse.osgitech.sjrws.whiteboard";

	private static final String FILTER = "(|(&(" + Constants.OBJECTCLASS + "=jakarta.ws.rs.core.Application)("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_BASE + "=*))("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_RESOURCE + "=true)(" + JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION
			+ "=true))";

	private record State(Selection selection, List<Deployment> deployments) {
	}

	private final BundleContext bundleContext;
	private final UpdateWorker worker = new UpdateWorker("sjrws-whiteboard", this::update);
	/** The API needs it before the first application is created. */
	@Reference
	RuntimeDelegate delegate;

	private final Map<ServiceReference<?>, WhiteboardService> services = new ConcurrentHashMap<>();
	private final Collection<WhiteboardService> holders = services.values();
	private final Set<Deployment> retired = ConcurrentHashMap.newKeySet();
	/** What is wanted, written by events. */
	private volatile ServerTransport wantedTransport;
	private volatile Settings wantedSettings;
	private volatile boolean started;
	private volatile boolean closing;

	/** Everything below is only changed by the worker. */
	private volatile State state;
	private final Map<WhiteboardService.Properties, Failure> failures = new IdentityHashMap<>();
	private volatile Server server;
	private volatile ServiceRegistration<JakartarsServiceRuntime> registration;
	private Map<String, Object> runtimeProperties = Map.of();
	/** The failures which are in the log. */
	private Map<String, Failure> reported = Map.of();
	private long changeCount;
	/** Service ids. A component which could not be set up is tried again with other extensions. */
	private List<Long> knownExtensions = List.of();

	/** @throws IllegalArgumentException if a value is not valid */
	@Activate
	public Whiteboard(BundleContext bundleContext, Map<String, Object> configuration) {
		this.bundleContext = bundleContext;
		wantedSettings = Settings.of(configuration);
	}

	/** Called when all services which already exist are bound, so they are handled by one update. */
	@Activate
	void start() {
		started = true;
		worker.schedule();
	}

	/** Leaves nothing behind: no port, no thread, no service in use. */
	@Deactivate
	void stop() {
		closing = true;
		// the only wait: the services are unbound after this, and each of them would wait again for the same requests
		worker.await(worker.schedule(), graceSeconds() * 2L);
		// services which are still in use by a request that does not end are returned by the framework
	}

	private int graceSeconds() {
		return wantedSettings.options().shutdownTimeout();
	}

	// ---- events ----

	private CompletableFuture<Void> schedule() {
		return started ? worker.schedule() : CompletableFuture.completedFuture(null);
	}

	@Modified
	void modified(Map<String, Object> configuration) {
		try {
			wantedSettings = Settings.of(configuration);
		} catch (IllegalArgumentException e) {
			LOG.log(Level.ERROR, "The new configuration of " + PID + " is not valid, the previous one is kept: " + e.getMessage(), e);
			return;
		}
		schedule();
	}

	@Reference(policy = ReferencePolicy.DYNAMIC, policyOption = ReferencePolicyOption.GREEDY)
	void bindTransport(ServerTransport transport) {
		wantedTransport = transport;
		schedule();
	}

	/** A better transport is bound before the previous one is unbound. */
	void unbindTransport(ServerTransport transport) {
		if (wantedTransport == transport) {
			wantedTransport = null;
		}
		CompletableFuture<Void> pass = schedule();
		Server current = server;
		if (!closing && current != null && current.uses(transport)) {
			// the transport must not be used after this event
			worker.await(pass, graceSeconds() * 2L);
		}
	}

	@Reference(service = AnyService.class, target = FILTER, cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
	void bindService(ServiceReference<Object> reference) {
		services.put(reference, new WhiteboardService(bundleContext, reference));
		schedule();
	}

	void updatedService(ServiceReference<Object> reference) {
		WhiteboardService holder = services.get(reference);
		if (holder != null) {
			holder.update();
			schedule();
		}
	}

	void unbindService(ServiceReference<Object> reference) {
		WhiteboardService holder = services.remove(reference);
		if (holder != null) {
			// from now on requests do not get the service any more
			holder.setGone();
			if (closing) {
				// stop() has already waited, with one deadline for all services
				return;
			}
			worker.await(CompletableFuture.allOf(schedule(), holder.unused()), graceSeconds());
		}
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
		report(current.selection());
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
		List<Long> extensions = known.stream().filter(p -> p.flag(JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION))
				.map(WhiteboardService.Properties::id).sorted().toList();
		boolean retry = !extensions.equals(knownExtensions);
		knownExtensions = extensions;
		failures.values().removeIf(f -> retry || f.reason() == DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE);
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

	private Failure fail(Candidate candidate, int reason, Throwable cause) {
		if (candidate.holder == null) {
			throw new IllegalStateException("The default application cannot be created", cause);
		}
		String message = (reason == DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE ? "the service cannot be obtained"
				: "it cannot be set up") + (cause == null ? "" : ": " + cause);
		Failure failure = new Failure(reason, message, cause);
		failures.put(candidate.properties, failure);
		return failure;
	}

	@Override
	public Failure failure(Candidate candidate) {
		Failure known = failures.get(candidate.properties);
		if (known != null || candidate.role == Role.EXTENSION) {
			return known;
		}
		try {
			return candidate.holder.type() != null ? null
					: fail(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, null);
		} catch (RuntimeException | LinkageError e) {
			return fail(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, e);
		}
	}

	/** Logs what does not work since the last update, and what works again. */
	private void report(Selection selection) {
		Map<String, Failure> current = new HashMap<>();
		for (Candidate candidate : selection.candidates) {
			if (!candidate.holder.gone()) {
				report(candidate, current);
			}
		}
		if (selection.implicitDefault != null) {
			report(selection.implicitDefault, current);
		}
		reported = current;
	}

	private void report(Candidate candidate, Map<String, Failure> current) {
		String key = candidate.toString();
		Failure previous = reported.get(key);
		Failure failure = candidate.failure;
		if (failure == null) {
			if (previous != null) {
				LOG.log(Level.INFO, "The {0} is available now", key);
			}
			return;
		}
		current.put(key, failure);
		if (!failure.isSame(previous)) {
			// something that is missing often comes a moment later, and the implicit application is meant to be replaced
			Level level = candidate.locked ? Level.ERROR
					: failure.isBroken() || failure.reason() == DTOConstants.FAILURE_REASON_DUPLICATE_NAME
							|| failure.reason() == DTOConstants.FAILURE_REASON_NOT_AN_EXTENSION_TYPE ? Level.WARNING
									: candidate.holder == null ? Level.DEBUG : Level.INFO;
			LOG.log(level, "The " + key + " is not available: " + failure.message(), failure.cause());
		}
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
