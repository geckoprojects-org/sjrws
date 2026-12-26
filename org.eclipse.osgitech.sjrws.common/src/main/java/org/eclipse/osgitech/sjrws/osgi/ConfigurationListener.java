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

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Collections;
import java.util.Dictionary;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.ManagedService;
import org.osgi.service.cm.ManagedServiceFactory;

/** Receives a configuration from the Configuration Admin Service, which does not have to be installed. */
public final class ConfigurationListener {

	/** A separate class, so that the interface is only loaded if it exists. */
	private static final class Service implements ManagedService {

		private static final Logger LOG = System.getLogger(ConfigurationListener.class.getName());

		private final Consumer<Map<String, Object>> consumer;

		Service(Consumer<Map<String, Object>> consumer) {
			this.consumer = consumer;
		}

		static ServiceRegistration<?> register(BundleContext context, String pid, Consumer<Map<String, Object>> consumer) {
			Dictionary<String, Object> properties = new Hashtable<>();
			properties.put(Constants.SERVICE_PID, pid);
			return context.registerService(ManagedService.class, new Service(consumer), properties);
		}

		@Override
		public void updated(Dictionary<String, ?> properties) {
			try {
				consumer.accept(properties == null ? null : Collections.unmodifiableMap(copy(properties)));
			} catch (IllegalArgumentException e) {
				LOG.log(Level.ERROR, "The configuration is not valid, the previous one is kept", e);
			}
		}

		private static Map<String, Object> copy(Dictionary<String, ?> properties) {
			Map<String, Object> result = new HashMap<>();
			Collections.list(properties.keys()).forEach(k -> result.put(k, properties.get(k)));
			return result;
		}
	}

	private static final class Factory implements ManagedServiceFactory {

		private final String name;
		private final BiConsumer<String, Map<String, Object>> consumer;

		Factory(String name, BiConsumer<String, Map<String, Object>> consumer) {
			this.name = name;
			this.consumer = consumer;
		}

		static ServiceRegistration<?> register(BundleContext context, String pid,
				BiConsumer<String, Map<String, Object>> consumer) {
			Dictionary<String, Object> properties = new Hashtable<>();
			properties.put(Constants.SERVICE_PID, pid);
			return context.registerService(ManagedServiceFactory.class, new Factory(pid, consumer), properties);
		}

		@Override
		public String getName() {
			return name;
		}

		@Override
		public void updated(String pid, Dictionary<String, ?> properties) {
			consumer.accept(pid, Collections.unmodifiableMap(Service.copy(properties)));
		}

		@Override
		public void deleted(String pid) {
			consumer.accept(pid, null);
		}
	}

	private ConfigurationListener() {
	}

	/**
	 * Registers the listener for the configurations of a factory.
	 *
	 * @param consumer gets the PID and the properties, or {@code null} if the configuration was deleted
	 * @return {@code null} if the interfaces of the Configuration Admin Service are not available
	 */
	public static ServiceRegistration<?> registerFactory(BundleContext context, String pid,
			BiConsumer<String, Map<String, Object>> consumer) {
		try {
			return Factory.register(context, pid, consumer);
		} catch (NoClassDefFoundError e) {
			return null;
		}
	}

	/**
	 * The properties which can be published as service properties. Our own settings are not among them,
	 * because they can contain passwords and every bundle can read service properties.
	 */
	public static Map<String, Object> publicProperties(Map<String, Object> configuration) {
		Map<String, Object> result = new HashMap<>();
		configuration.forEach((name, value) -> {
			if (!name.startsWith("sjrws.") && !name.startsWith(".") && !name.startsWith("service.")) {
				result.put(name, value);
			}
		});
		return result;
	}

	/**
	 * Registers the listener.
	 *
	 * @param consumer gets the properties, or {@code null} if there is no configuration
	 * @return {@code null} if the interfaces of the Configuration Admin Service are not available
	 */
	public static ServiceRegistration<?> register(BundleContext context, String pid, Consumer<Map<String, Object>> consumer) {
		try {
			return Service.register(context, pid, consumer);
		} catch (NoClassDefFoundError e) {
			return null;
		}
	}
}
