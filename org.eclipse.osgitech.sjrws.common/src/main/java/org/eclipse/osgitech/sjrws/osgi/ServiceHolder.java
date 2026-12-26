/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.osgi;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.util.tracker.ServiceTracker;
import org.osgi.util.tracker.ServiceTrackerCustomizer;

/** Reports all services of a type, best one first, whenever something changes. */
public final class ServiceHolder<T> implements ServiceTrackerCustomizer<T, T>, AutoCloseable {

	private final BundleContext context;
	private final ConcurrentHashMap<ServiceReference<T>, T> services = new ConcurrentHashMap<>();
	private final Consumer<List<T>> listener;
	private final ServiceTracker<T, T> tracker;

	public ServiceHolder(BundleContext context, Class<T> type, Consumer<List<T>> listener) {
		this.context = context;
		this.listener = listener;
		this.tracker = new ServiceTracker<>(context, type, this);
	}

	/** Starts tracking. The listener is called at least once. */
	public void open() {
		listener.accept(List.of());
		tracker.open();
	}

	@Override
	public void close() {
		tracker.close();
	}

	private void changed() {
		List<ServiceReference<T>> references = new ArrayList<>(services.keySet());
		references.sort(Comparator.reverseOrder());
		Collection<T> result = new ArrayList<>(references.size());
		for (ServiceReference<T> reference : references) {
			T service = services.get(reference);
			if (service != null) {
				result.add(service);
			}
		}
		listener.accept(List.copyOf(result));
	}

	@Override
	public T addingService(ServiceReference<T> reference) {
		T service = context.getService(reference);
		if (service != null) {
			services.put(reference, service);
			changed();
		}
		return service;
	}

	@Override
	public void modifiedService(ServiceReference<T> reference, T service) {
		changed();
	}

	@Override
	public void removedService(ServiceReference<T> reference, T service) {
		services.remove(reference);
		changed();
		context.ungetService(reference);
	}
}
