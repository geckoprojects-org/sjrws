/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.inject;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Collection;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.osgitech.sjrws.spi.InjectionProvider.Injection;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider.Lease;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceObjects;
import org.osgi.framework.ServiceReference;

import jakarta.ws.rs.ServiceUnavailableException;

/**
 * Gets the best service each time. It holds nothing in between, neither a service nor a listener, so there is
 * nothing to clean up when the application or the service goes away.
 */
final class ServiceInjection<S> implements Injection {

	private static final Logger LOG = System.getLogger(ServiceInjection.class.getName());

	private record ServiceLease<S>(ServiceObjects<S> objects, S service, Object value) implements Lease {

		@Override
		public void release() {
			try {
				objects.ungetService(service);
			} catch (IllegalStateException | IllegalArgumentException e) {
				// the bundle is stopped or the service is gone, then the framework has already done it
			}
		}
	}

	/** An optional service which does not exist. */
	private record NoLease(Object value) implements Lease {

		@Override
		public void release() {
			// nothing is in use
		}
	}

	private final Bundle bundle;
	private final Class<S> type;
	private final String filter;
	private final boolean optional;
	private final String place;
	/** Whether the log tells that the service is missing. */
	private final AtomicBoolean missing = new AtomicBoolean();

	ServiceInjection(Bundle bundle, Class<S> type, String filter, boolean optional, String place) {
		this.bundle = bundle;
		this.type = type;
		this.filter = filter;
		this.optional = optional;
		this.place = place;
	}

	private String service() {
		return "service " + type.getName() + (filter == null ? "" : " with " + filter);
	}

	/** Only a hint, the service can still come. */
	void checkAvailable() {
		BundleContext context = bundle.getBundleContext();
		if (!optional && context != null && find(context) == null) {
			LOG.log(Level.INFO, "{0} waits for the {1}. Until then requests which need it get the status 503", place, service());
		}
	}

	private ServiceReference<S> find(BundleContext context) {
		if (filter == null) {
			return context.getServiceReference(type);
		}
		try {
			Collection<ServiceReference<S>> references = context.getServiceReferences(type, filter);
			return references.isEmpty() ? null : Collections.max(references);
		} catch (InvalidSyntaxException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public Lease acquire() {
		try {
			BundleContext context = bundle.getBundleContext();
			ServiceReference<S> reference = context == null ? null : find(context);
			while (reference != null) {
				ServiceObjects<S> objects = context.getServiceObjects(reference);
				S service = objects == null ? null : objects.getService();
				if (service != null) {
					if (missing.compareAndSet(true, false)) {
						LOG.log(Level.INFO, "The {0} for {1} is available now", service(), place);
					}
					return new ServiceLease<>(objects, service, optional ? Optional.of(service) : service);
				}
				// unregistered a moment ago, then there may be another one
				ServiceReference<S> next = find(context);
				reference = reference.equals(next) ? null : next;
			}
		} catch (IllegalStateException e) {
			LOG.log(Level.DEBUG, "The bundle was stopped", e);
		}
		if (optional) {
			return new NoLease(Optional.empty());
		}
		if (missing.compareAndSet(false, true)) {
			LOG.log(Level.WARNING, "The request is answered with 503, because {0} needs the {1}, but it is not available", place,
					service());
		}
		throw new ServiceUnavailableException("The " + service() + " is not available");
	}
}
