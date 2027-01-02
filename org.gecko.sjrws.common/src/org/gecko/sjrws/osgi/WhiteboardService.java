/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.osgi;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceObjects;
import org.osgi.framework.ServiceReference;

/**
 * A whiteboard service. Counts everything which was obtained from it, so that it is known when an
 * unregistered service is no longer in use.
 */
public final class WhiteboardService {

	/** The properties at one point in time, a new one for each modification. */
	public record Properties(Map<String, Object> values, long id, int ranking) {

		/** Best one first, like {@link ServiceReference#compareTo(Object)}, but for this point in time. */
		public static final Comparator<Properties> ORDER = Comparator.comparingInt(Properties::ranking).reversed()
				.thenComparingLong(Properties::id);

		public String text(String name) {
			return values.get(name) instanceof String s ? s : null;
		}

		public boolean flag(String name) {
			Object value = values.get(name);
			return value instanceof Boolean b ? b : value instanceof String s && Boolean.parseBoolean(s.trim());
		}

		/**
		 * A filter which matches if one of several filters does.
		 *
		 * @return {@code null} if the property does not exist
		 * @throws InvalidSyntaxException if one of them is not valid
		 */
		public Filter anyFilter(String name) throws InvalidSyntaxException {
			List<String> filters = texts(name);
			Filter single = null;
			for (String filter : filters) {
				// each one on its own, together they could be valid by accident
				single = FrameworkUtil.createFilter(filter);
			}
			return filters.size() < 2 ? single : FrameworkUtil.createFilter("(|" + String.join("", filters) + ")");
		}

		/** The type {@code String+}. An element which is {@code null} becomes a text that is no valid filter, so it is reported. */
		public List<String> texts(String name) {
			return switch (values.get(name)) {
			case String s -> List.of(s);
			case String[] array -> Arrays.stream(array).map(Objects::toString).toList();
			case Iterable<?> i -> {
				Stream.Builder<String> result = Stream.builder();
				i.forEach(v -> result.add(String.valueOf(v)));
				yield result.build().toList();
			}
			case null, default -> List.of();
			};
		}
	}

	private final ServiceReference<Object> reference;
	private final ServiceObjects<Object> objects;
	private final boolean perRequest;
	private final String description;
	private final CompletableFuture<Void> unused = new CompletableFuture<>();
	private volatile Properties properties;
	private volatile boolean gone;

	/** Never changes once it is known. */
	private volatile Class<?> type;

	/** Everything below is guarded by this. */
	private int uses;
	private Object shared;
	private int sharedUses;
	private boolean keepShared;

	public WhiteboardService(BundleContext context, ServiceReference<Object> reference) {
		this.reference = reference;
		this.objects = context.getServiceObjects(reference);
		this.perRequest = Constants.SCOPE_PROTOTYPE.equals(reference.getProperty(Constants.SERVICE_SCOPE));
		Bundle bundle = reference.getBundle();
		this.description = "service " + reference.getProperty(Constants.SERVICE_ID) + ", bundle "
				+ (bundle == null ? "unknown" : bundle.getSymbolicName());
		update();
	}

	/** For messages: the id and the bundle. */
	@Override
	public String toString() {
		return description;
	}

	/**
	 * The properties of a component which can be published as service properties. Our own settings are
	 * not among them, because they can contain passwords and every bundle can read service properties.
	 */
	public static Map<String, Object> publicProperties(Map<String, Object> configuration) {
		Map<String, Object> result = new HashMap<>();
		configuration.forEach((name, value) -> {
			if (!name.startsWith("sjrws.") && !name.startsWith(".") && !name.startsWith("service.")
					&& !name.startsWith("component.")) {
				result.put(name, value);
			}
		});
		return result;
	}

	public void update() {
		Map<String, Object> values = new HashMap<>();
		for (String key : reference.getPropertyKeys()) {
			values.put(key, reference.getProperty(key));
		}
		properties = new Properties(values, (Long) values.get(Constants.SERVICE_ID),
				values.get(Constants.SERVICE_RANKING) instanceof Integer i ? i : 0);
	}

	public Properties properties() {
		return properties;
	}

	public boolean implementsType(String name) {
		return Arrays.asList((String[]) properties.values().get(Constants.OBJECTCLASS)).contains(name);
	}

	/** Whether each request gets an instance of its own. */
	public boolean isPrototype() {
		return perRequest;
	}

	/** The service is or will be unregistered. New requests do not get it any more. */
	public void setGone() {
		boolean idle;
		synchronized (this) {
			gone = true;
			idle = uses == 0;
		}
		if (idle) {
			unused.complete(null);
		} else {
			drop();
		}
	}

	public boolean gone() {
		return gone;
	}

	/** Completed when the service is gone and everything which was obtained from it is returned. */
	public CompletableFuture<Void> unused() {
		return unused;
	}

	/** Gets an instance of its own for the caller, for a service without prototype scope the usual one. */
	public Object acquire() {
		synchronized (this) {
			if (gone) {
				return null;
			}
			uses++;
		}
		// the framework calls a service factory, so no lock may be held here
		Object service = null;
		try {
			service = objects == null ? null : objects.getService();
		} catch (IllegalStateException e) {
			// this bundle is stopping
		} finally {
			if (service == null) {
				unuse();
			}
		}
		return service;
	}

	/** Returns the result of {@link #acquire()}. */
	public void giveBack(Object service) {
		try {
			objects.ungetService(service);
		} catch (IllegalStateException | IllegalArgumentException e) {
			// this bundle is stopped or the service is unregistered, so the framework already did it
		} finally {
			unuse();
		}
	}

	private void unuse() {
		synchronized (this) {
			if (--uses > 0 || !gone) {
				return;
			}
		}
		unused.complete(null);
	}

	/**
	 * Lets all requests share an instance, because getting it each time would create and destroy the
	 * component again and again. Does nothing for prototype scope.
	 *
	 * @return false if the service is not available
	 */
	public boolean retain() {
		if (perRequest) {
			return !gone;
		}
		synchronized (this) {
			if (keepShared) {
				return !gone;
			}
		}
		// only called by the worker, so there is no other instance in the meantime
		Object service = acquire();
		if (service == null) {
			return false;
		}
		boolean superfluous;
		synchronized (this) {
			keepShared = !gone;
			superfluous = gone || shared != null;
			if (!superfluous) {
				shared = service;
			}
		}
		if (superfluous) {
			giveBack(service);
		}
		return !gone;
	}

	/**
	 * The class of the service. Only the first call needs an instance, because getting it each time
	 * would activate a component again and again which nobody uses.
	 *
	 * @return {@code null} if the service is not available
	 */
	public Class<?> type() {
		Class<?> known = type;
		if (known != null) {
			return known;
		}
		if (perRequest) {
			Object service = acquire();
			if (service != null) {
				known = service.getClass();
				giveBack(service);
			}
		} else if (retain()) {
			synchronized (this) {
				// it can be unregistered since then
				known = shared == null ? null : shared.getClass();
			}
		}
		type = known;
		return known;
	}

	/** The opposite of {@link #retain()}: the instance is returned as soon as no request uses it. */
	public void drop() {
		Object service;
		synchronized (this) {
			keepShared = false;
			service = takeUnused();
		}
		if (service != null) {
			giveBack(service);
		}
	}

	private Object takeUnused() {
		if (keepShared || sharedUses > 0) {
			return null;
		}
		Object service = shared;
		shared = null;
		return service;
	}

	/** An instance for a request. */
	public Object get() {
		if (perRequest) {
			return acquire();
		}
		synchronized (this) {
			if (gone || shared == null) {
				return null;
			}
			sharedUses++;
			return shared;
		}
	}

	public void release(Object instance) {
		if (perRequest) {
			giveBack(instance);
			return;
		}
		Object service;
		synchronized (this) {
			sharedUses--;
			service = takeUnused();
		}
		if (service != null) {
			giveBack(service);
		}
	}
}
