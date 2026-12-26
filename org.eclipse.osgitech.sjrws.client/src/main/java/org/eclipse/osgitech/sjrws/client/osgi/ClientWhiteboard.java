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
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.osgitech.sjrws.client.propertytypes.ClientWhiteboardConstants;
import org.eclipse.osgitech.sjrws.osgi.ConfigurationListener;
import org.eclipse.osgitech.sjrws.osgi.UpdateWorker;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.util.tracker.ServiceTracker;
import org.osgi.util.tracker.ServiceTrackerCustomizer;

/** Creates clients from configurations and adds the extensions which are registered as services. */
final class ClientWhiteboard implements ServiceTrackerCustomizer<Object, WhiteboardService> {

	private static final Logger LOG = System.getLogger(ClientWhiteboard.class.getName());

	private static final String FILTER = "(|(" + ClientWhiteboardConstants.CLIENT_SELECT + "=*)("
			+ JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION + "=true))";

	/** Cannot be configured, so it is there from the start and never replaced. */
	private static final ClientDefinition DEFAULT = ClientDefinition.of(ClientWhiteboardConstants.DEFAULT_CLIENT, Map.of());

	/** How long a service event waits for requests which use the service. */
	private static final int GRACE_SECONDS = 5;

	private final BundleContext context;
	private final UpdateWorker worker = new UpdateWorker("sjrws-client-whiteboard", this::update);
	private final Set<WhiteboardService> services = ConcurrentHashMap.newKeySet();
	private final Map<String, Map<String, Object>> configurations = new ConcurrentHashMap<>();
	private volatile boolean closing;
	private ServiceTracker<Object, WhiteboardService> tracker;

	/** Only used by the worker. */
	private final Map<String, NamedClient> clients = new HashMap<>();

	ClientWhiteboard(BundleContext context) {
		this.context = context;
	}

	void start() {
		ConfigurationListener.registerFactory(context, ClientWhiteboardConstants.PID, (pid, properties) -> {
			if (properties == null) {
				configurations.remove(pid);
			} else {
				configurations.put(pid, properties);
			}
			worker.schedule();
		});
		try {
			tracker = new ServiceTracker<>(context, context.createFilter(FILTER), this);
		} catch (InvalidSyntaxException e) {
			throw new IllegalStateException(e);
		}
		tracker.open();
		// the default client is available as soon as the bundle is started
		worker.await(worker.schedule(), GRACE_SECONDS);
	}

	void stop() {
		closing = true;
		worker.await(worker.schedule(), GRACE_SECONDS);
		tracker.close();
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
				clients.computeIfAbsent(name, n -> new NamedClient(context)).update(definition, services);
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

	@Override
	public WhiteboardService addingService(ServiceReference<Object> reference) {
		WhiteboardService service = new WhiteboardService(context, reference);
		services.add(service);
		worker.schedule();
		return service;
	}

	@Override
	public void modifiedService(ServiceReference<Object> reference, WhiteboardService service) {
		service.update();
		worker.schedule();
	}

	@Override
	public void removedService(ServiceReference<Object> reference, WhiteboardService service) {
		service.setGone();
		services.remove(service);
		worker.await(CompletableFuture.allOf(worker.schedule(), service.unused()), GRACE_SECONDS);
	}
}
