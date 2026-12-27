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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.InvalidComponentException;
import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.ResourceClass;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Candidate;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Target;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.core.Application;

/**
 * An application with the instances of its extensions. The services are returned when the deployment
 * is retired and no request uses it any more.
 */
final class Deployment {

	/** A service which prevents the deployment. */
	static final class Failure extends Exception {

		private static final long serialVersionUID = 1L;

		final transient Candidate candidate;
		final int reason;

		Failure(Candidate candidate, int reason, Throwable cause) {
			super(cause);
			this.candidate = candidate;
			this.reason = reason;
		}
	}

	private record Use(WhiteboardService holder, Object service) {
	}

	final Target target;
	final List<Object> key;
	private final List<Use> uses = new ArrayList<>();
	private final Map<Candidate, Object> instances = new IdentityHashMap<>();
	private final Map<ResourceClass, Candidate> models = new IdentityHashMap<>();
	private final Set<ResourceClass> ownModels = Collections.newSetFromMap(new IdentityHashMap<>());
	private ApplicationHandler handler;

	private Deployment(Target target) {
		this.target = target;
		this.key = target.key();
	}

	/** @throws Failure if one of the services cannot be used, nothing is left behind */
	static Deployment create(Target target, String context) throws Failure {
		Deployment result = new Deployment(target);
		boolean complete = false;
		try {
			result.build(context);
			complete = true;
			return result;
		} finally {
			if (!complete) {
				result.giveBack();
			}
		}
	}

	private Object use(Candidate candidate) throws Failure {
		Object service;
		try {
			service = candidate.holder.acquire();
		} catch (RuntimeException | LinkageError e) {
			throw new Failure(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, e);
		}
		if (service == null) {
			throw new Failure(candidate, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, null);
		}
		uses.add(new Use(candidate.holder, service));
		instances.put(candidate, service);
		return service;
	}

	private void build(String context) throws Failure {
		Application application = target.application.holder == null ? new Application() : (Application) use(target.application);
		for (Candidate extension : target.extensions) {
			use(extension);
		}
		List<ResourceClass> services = new ArrayList<>(target.resources.size());
		for (Candidate resource : target.resources) {
			retain(resource);
			try {
				ResourceClass model = ResourceClass.of(resource.holder.type(), new Instances(resource.holder));
				if (model.pattern() == null) {
					throw new IllegalArgumentException(model.type().getName() + " has no @Path annotation");
				}
				models.put(model, resource);
				services.add(model);
			} catch (RuntimeException | LinkageError e) {
				throw invalid(resource, e);
			}
		}
		try {
			handler = handler(context, application, target.extensions, services, ownModels);
		} catch (InvalidComponentException e) {
			throw invalid(owner(e.component()), e.getCause());
		} catch (RuntimeException | LinkageError e) {
			throw invalid(culprit(context, application, services), e);
		}
	}

	/** Requests share the instance of a resource which has no prototype scope. */
	private static void retain(Candidate resource) throws Failure {
		boolean available;
		try {
			available = resource.holder.retain();
		} catch (RuntimeException | LinkageError e) {
			throw new Failure(resource, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, e);
		}
		if (!available) {
			throw new Failure(resource, DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE, null);
		}
	}

	/**
	 * Calls the application and the extensions, so everything can fail here.
	 *
	 * @param own collects the resources of the application itself
	 */
	private ApplicationHandler handler(String context, Application application, List<Candidate> extensions,
			List<ResourceClass> services, Collection<ResourceClass> own) {
		Config config = new Config(RuntimeType.SERVER);
		List<ResourceClass> resources = new ArrayList<>();
		application.getProperties().forEach(config::setProperty);
		config.setProperty(JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_SERVICE_PROPERTIES,
				Collections.unmodifiableMap(target.application.selectable));
		ApplicationHandler.addComponents(application, config, resources);
		own.addAll(resources);
		for (Candidate extension : extensions) {
			config.registerService(instances.get(extension), Extensions.contracts(extension.holder));
		}
		resources.addAll(services);
		return new ApplicationHandler(context + target.base, target.base, application, config, resources, List.of(new PromiseAdapter()));
	}

	private boolean fails(String context, Application application, List<Candidate> extensions, List<ResourceClass> services) {
		try {
			// a set-up that works is given up again, so its providers are cleaned up
			handler(context, application, extensions, services, new ArrayList<>()).retire(() -> {
			});
			return false;
		} catch (RuntimeException | LinkageError e) {
			return true;
		}
	}

	/**
	 * Finds the service because of which the application cannot be set up, when the failure does not
	 * tell it: the application is set up again with more and more of its services, and the first one
	 * with which it fails is the one. Otherwise one broken extension would take the application and
	 * all others it selects with it. Only runs after a failure, each attempt is as expensive as a deployment.
	 */
	private Candidate culprit(String context, Application application, List<ResourceClass> services) {
		List<Candidate> extensions = target.extensions;
		if (extensions.isEmpty() && services.isEmpty() || fails(context, application, List.of(), List.of())) {
			return target.application;
		}
		Candidate extension = firstFailing(context, application, List.of());
		if (extension != null) {
			return extension;
		}
		for (int i = 1; i <= services.size(); i++) {
			List<ResourceClass> some = services.subList(0, i);
			if (fails(context, application, extensions, some)) {
				// an extension can fail only for this resource, for example a ParamConverterProvider
				extension = fails(context, application, List.of(), some) ? null : firstFailing(context, application, some);
				return extension != null ? extension : models.get(some.get(i - 1));
			}
		}
		// only fails sometimes
		return target.application;
	}

	private Candidate firstFailing(String context, Application application, List<ResourceClass> services) {
		for (int i = 1; i <= target.extensions.size(); i++) {
			if (fails(context, application, target.extensions.subList(0, i), services)) {
				return target.extensions.get(i - 1);
			}
		}
		return null;
	}

	/** The service a component comes from. Those without a service of their own belong to the application. */
	private Candidate owner(Object component) {
		if (component instanceof ResourceClass model && models.containsKey(model)) {
			return models.get(model);
		}
		for (Map.Entry<Candidate, Object> entry : instances.entrySet()) {
			if (entry.getValue() == component) {
				return entry.getKey();
			}
		}
		return target.application;
	}

	private static Failure invalid(Candidate candidate, Throwable cause) {
		return new Failure(candidate, DTOConstants.FAILURE_REASON_VALIDATION_FAILED, cause);
	}

	ApplicationHandler handler() {
		return handler;
	}

	/** The instance of an extension. */
	Object instance(Candidate extension) {
		return instances.get(extension);
	}

	/** The model of a resource service. */
	ResourceClass model(Candidate resource) {
		for (Map.Entry<ResourceClass, Candidate> entry : models.entrySet()) {
			if (entry.getValue() == resource) {
				return entry.getKey();
			}
		}
		return null;
	}

	/** The resources which are part of the application service itself. */
	Set<ResourceClass> ownModels() {
		return ownModels;
	}

	/** Ends the streams of services which are gone. If it is the application or an extension, all of them. */
	void disconnectGone() {
		handler.disconnect(uses.stream().anyMatch(u -> u.holder().gone()));
	}

	void disconnectAll() {
		handler.disconnect(true);
	}

	/** Returns the services as soon as the running requests are complete. */
	void retire(Runnable done) {
		handler.retire(() -> {
			giveBack();
			done.run();
		});
	}

	private void giveBack() {
		uses.forEach(u -> u.holder().giveBack(u.service()));
	}
}
