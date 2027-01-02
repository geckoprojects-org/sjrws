/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.whiteboard;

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
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.osgi.UpdateWorker;
import org.gecko.sjrws.server.ApplicationHandler;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.gecko.sjrws.server.transport.UnavailableException;
import org.gecko.sjrws.whiteboard.Selection.Candidate;
import org.gecko.sjrws.whiteboard.Selection.Failure;
import org.gecko.sjrws.whiteboard.Selection.Role;
import org.gecko.sjrws.whiteboard.Selection.Target;
import org.gecko.sjrws.osgi.WhiteboardService;
import org.osgi.annotation.bundle.Capability;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceFactory;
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
public final class Whiteboard implements Selection.Inspector {

	private static final Logger LOG = System.getLogger(Whiteboard.class.getName());

	static final String PID = "org.gecko.sjrws.whiteboard";

	private static final String FILTER = "(|(&(" + Constants.OBJECTCLASS + "=jakarta.ws.rs.core.Application)("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_BASE + "=*))("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_RESOURCE + "=true)(" + JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION
			+ "=true))";

	/** Seconds between two attempts to start the server, at most. */
	private static final int MAX_RETRY_DELAY = 30;

	private record State(Selection selection, List<Deployment> deployments) {
	}

	/**
	 * A failure with the services of the application in which it happened. When one of them changes,
	 * the service is tried again.
	 */
	private record Attempt(Failure failure, List<WhiteboardService.Properties> involved) {
	}

	/**
	 * A start of the server which did not work. It is tried again when the delay is over.
	 *
	 * @param waiting the reason if it only makes sense to try again after a change, otherwise {@code null}
	 */
	private record FailedStart(ServerTransport transport, Settings settings, int attempts, long retryAt, String waiting) {

		boolean isFor(ServerTransport otherTransport, Settings otherSettings) {
			return transport == otherTransport && settings == otherSettings;
		}
	}

	/** Each bundle gets a view of its own, which knows the reference before the registration returns. */
	private final class Runtimes implements ServiceFactory<JakartarsServiceRuntime> {

		@Override
		public JakartarsServiceRuntime getService(Bundle bundle, ServiceRegistration<JakartarsServiceRuntime> own) {
			ServiceReference<JakartarsServiceRuntime> reference = own.getReference();
			return () -> runtimeDTO(reference);
		}

		@Override
		public void ungetService(Bundle bundle, ServiceRegistration<JakartarsServiceRuntime> own, JakartarsServiceRuntime service) {
			// nothing is held
		}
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
	/** Whether the transport told that its environment changed, since the worker looked at it. */
	private volatile boolean transportChanged;
	private volatile boolean started;
	private volatile boolean closing;

	/** Everything below is only changed by the worker. */
	private volatile State state;
	private final Map<WhiteboardService.Properties, Attempt> failures = new IdentityHashMap<>();
	/** Of the implicit default application, which has no service. */
	private Attempt defaultFailure;
	private volatile Server server;
	private volatile ServiceRegistration<JakartarsServiceRuntime> registration;
	private Map<String, Object> runtimeProperties = Map.of();
	/** Whether the properties of the runtime service changed since they were published. */
	private boolean propertiesChanged;
	private FailedStart failedStart;
	/** Waits for the next attempt to start the server, only exists in the meantime. */
	private Thread retry;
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

	/** The transport changes its properties when the server it adds itself to has changed. */
	void updatedTransport(ServerTransport transport) {
		transportChanged = true;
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
		if (registration == null) {
			// Services can select the whiteboard by properties which only the framework knows. So it is
			// registered before anything is routed, otherwise an application would run without such a filter.
			publish();
		}
		State previous = state;
		State current = deploy(previous == null ? List.of() : previous.deployments());
		// from here on they are retired by the next update or when the server stops, whatever happens
		state = current;
		try {
			server.setApplications(current.deployments().stream().map(Deployment::handler).toList());
		} finally {
			if (previous != null) {
				retire(previous.deployments().stream().filter(d -> !current.deployments().contains(d)).toList());
			}
		}
		report(current.selection());
		current.deployments().forEach(Deployment::disconnectGone);
		retired.forEach(Deployment::disconnectGone);
		retain(current);
		if (propertiesChanged || previous == null || !previous.selection().isSame(current.selection())) {
			publish();
		}
	}

	/** A service can select the whiteboard by its service id, which only the framework knows. */
	private void setRuntimeProperties() {
		Map<String, Object> all = new HashMap<>(server.runtimeProperties());
		if (registration != null) {
			ServiceReference<?> reference = registration.getReference();
			for (String key : List.of(Constants.SERVICE_ID, Constants.SERVICE_BUNDLEID, Constants.SERVICE_SCOPE, Constants.OBJECTCLASS)) {
				all.put(key, reference.getProperty(key));
			}
		}
		runtimeProperties = all;
		propertiesChanged = true;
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

	/**
	 * Creates the missing deployments. Starts again without a service that turns out not to work.
	 * Whatever happens, a deployment which is not part of the result is retired.
	 */
	private State deploy(List<Deployment> existing) {
		Set<WhiteboardService.Properties> known = Collections.newSetFromMap(new IdentityHashMap<>());
		holders.forEach(h -> known.add(h.properties()));
		failures.keySet().retainAll(known);
		// maybe it works now
		List<Long> extensions = known.stream().filter(p -> p.flag(JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION))
				.map(WhiteboardService.Properties::id).sorted().toList();
		boolean retry = !extensions.equals(knownExtensions);
		knownExtensions = extensions;
		failures.values().removeIf(a -> retry || isOutdated(a, known));
		if (defaultFailure != null && (retry || isOutdated(defaultFailure, known))) {
			defaultFailure = null;
		}
		List<Deployment> created = new ArrayList<>();
		List<Deployment> result = List.of();
		try {
			for (;;) {
				Selection selection = new Selection(holders, runtimeProperties, this);
				List<Deployment> deployments = new ArrayList<>(selection.targets.size());
				boolean failed = false;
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
							fail(e.candidate, e.reason, e.getCause(), target);
							failed = true;
							break;
						}
					}
					deployments.add(deployment);
				}
				if (!failed) {
					result = deployments;
					return new State(selection, deployments);
				}
			}
		} finally {
			// created before a service failed or the update was aborted, no request has ever seen them
			created.removeAll(result);
			created.forEach(d -> d.retire(() -> {
			}));
		}
	}

	/** Whether one of the services changed or is gone with which it failed. */
	private static boolean isOutdated(Attempt attempt, Set<WhiteboardService.Properties> known) {
		return attempt.failure().reason() == DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE
				|| !known.containsAll(attempt.involved());
	}

	private static Deployment find(List<Object> key, List<Deployment> deployments) {
		for (Deployment deployment : deployments) {
			if (deployment.key.equals(key)) {
				return deployment;
			}
		}
		return null;
	}

	/**
	 * Remembers that a service does not work, so that the next selection leaves it out. Never fails
	 * itself: the implicit default application has no service, but can fail like any other.
	 *
	 * @param target the application in which it happened, {@code null} if it does not depend on others
	 */
	private Failure fail(Candidate candidate, int reason, Throwable cause, Target target) {
		String message = (reason == DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE ? "the service cannot be obtained"
				: "it cannot be set up") + (cause == null ? "" : ": " + cause);
		Failure failure = new Failure(reason, message, cause);
		List<WhiteboardService.Properties> involved = new ArrayList<>();
		if (target != null) {
			for (List<Candidate> part : List.of(List.of(target.application), target.extensions, target.resources)) {
				part.stream().filter(c -> c.holder != null && c != candidate).forEach(c -> involved.add(c.properties));
			}
		}
		Attempt attempt = new Attempt(failure, involved);
		if (candidate.holder == null) {
			defaultFailure = attempt;
		} else {
			failures.put(candidate.properties, attempt);
		}
		return failure;
	}

	@Override
	public Failure failure(Candidate candidate) {
		Attempt known = candidate.holder == null ? defaultFailure : failures.get(candidate.properties);
		if (known != null) {
			return known.failure();
		}
		if (candidate.holder == null || candidate.role == Role.EXTENSION) {
			return null;
		}
		try {
			if (candidate.holder.type() == null) {
				return fail(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, null, null);
			}
		} catch (RuntimeException | LinkageError e) {
			return fail(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, e, null);
		}
		if (candidate.role == Role.APPLICATION) {
			try {
				readBase(candidate);
			} catch (RuntimeException | LinkageError e) {
				return fail(candidate, DTOConstants.FAILURE_REASON_VALIDATION_FAILED,
						new IllegalArgumentException("its base path cannot be used: " + e, e), null);
			}
		}
		return null;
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
		try {
			return readBase(application);
		} catch (RuntimeException | LinkageError e) {
			// already reported as the failure of the application
			return null;
		}
	}

	private static String readBase(Candidate application) {
		String base = ApplicationHandler.normalizeBase(
				String.valueOf(application.properties.values().get(JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_BASE)));
		// the type is known since the service was inspected, also if it is unregistered in the meantime
		Class<?> type = application.failed() ? null : application.holder.type();
		return type == null ? base : base + ApplicationHandler.applicationPath(type.asSubclass(Application.class));
	}

	/** Starts or stops the server if the transport or the configuration changed. */
	private void updateServer() {
		// before the state is read, so that a change after this is seen by the next update
		boolean changed = transportChanged;
		transportChanged = false;
		Settings newSettings = wantedSettings;
		ServerTransport newTransport = wantedTransport;
		if (server != null && server.canUse(newTransport, newSettings) && !server.isStale()) {
			if (!server.hasRuntimeProperties(newSettings)) {
				// nothing the server reads, so no connection is closed for it
				server = server.with(newSettings);
				setRuntimeProperties();
			}
			return;
		}
		if (server != null) {
			// the runtime service stays if only the configuration changes
			shutDown(!server.uses(newTransport));
		}
		if (newTransport == null) {
			stopRetry();
			failedStart = null;
			return;
		}
		if (failedStart != null && failedStart.isFor(newTransport, newSettings)
				&& (failedStart.waiting() != null ? !changed : System.nanoTime() - failedStart.retryAt() < 0)) {
			// other events do not make the port free
			return;
		}
		try {
			server = Server.start(newTransport, newSettings);
			failedStart = null;
			setRuntimeProperties();
		} catch (UnavailableException e) {
			unregister();
			waitForChange(newTransport, newSettings, e);
		} catch (IOException | RuntimeException e) {
			unregister();
			retryLater(newTransport, newSettings, e);
		}
	}

	/**
	 * Nothing changes by itself here, so nothing is tried again until the transport or the configuration
	 * tells a change. The reason is logged once, however often the transport changes without success.
	 */
	private void waitForChange(ServerTransport transport, Settings settings, UnavailableException cause) {
		String reason = String.valueOf(cause.getMessage());
		boolean again = failedStart != null && failedStart.isFor(transport, settings) && reason.equals(failedStart.waiting());
		stopRetry();
		failedStart = new FailedStart(transport, settings, 1, 0, reason);
		if (!again) {
			LOG.log(Level.WARNING, "The whiteboard of the configuration {0} is not started: {1}", PID, reason);
		}
	}

	/** A port is often only in use for a while, for example by the previous process. */
	private void retryLater(ServerTransport transport, Settings settings, Exception cause) {
		boolean again = failedStart != null && failedStart.isFor(transport, settings) && failedStart.waiting() == null;
		int attempts = again ? failedStart.attempts() + 1 : 1;
		long delay = Math.min(MAX_RETRY_DELAY, 1L << Math.min(attempts - 1, 5));
		failedStart = new FailedStart(transport, settings, attempts, System.nanoTime() + TimeUnit.SECONDS.toNanos(delay), null);
		if (again) {
			LOG.log(Level.DEBUG, "The server still cannot be started", cause);
		} else {
			LOG.log(Level.ERROR, "The server cannot be started at " + settings.options()
					+ ", so no application can be reached and there is no JakartarsServiceRuntime. It is tried again until it works, at least every "
					+ MAX_RETRY_DELAY + " seconds. If the address is in use, stop the other program or change " + ServerOptions.PORT
					+ " or " + ServerOptions.HOST + " in the configuration " + PID, cause);
		}
		stopRetry();
		retry = Thread.ofVirtual().name("sjrws-whiteboard-retry").start(() -> {
			try {
				TimeUnit.SECONDS.sleep(delay);
				schedule();
			} catch (InterruptedException e) {
				// not needed any more
			}
		});
	}

	private void stopRetry() {
		if (retry != null) {
			retry.interrupt();
			retry = null;
		}
	}

	/** Removes everything that can be reached by a request, in the opposite order of its creation. */
	private void shutDown(boolean unregister) {
		stopRetry();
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
		propertiesChanged = false;
		if (registration == null) {
			registration = bundleContext.registerService(JakartarsServiceRuntime.class, new Runtimes(), properties);
			setRuntimeProperties();
			propertiesChanged = false;
		} else {
			registration.setProperties(properties);
		}
	}

	/**
	 * Can be called at any time, also by a listener while the service is being registered and while
	 * the server is started again: then there is no application.
	 */
	private RuntimeDTO runtimeDTO(ServiceReference<JakartarsServiceRuntime> reference) {
		State current = state;
		return current == null ? Dtos.runtime(reference, Selection.empty(), List.of())
				: Dtos.runtime(reference, current.selection(), current.deployments());
	}
}
