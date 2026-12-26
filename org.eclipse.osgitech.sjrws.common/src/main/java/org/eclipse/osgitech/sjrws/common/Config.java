/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.osgitech.sjrws.spi.ContextValueProvider;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider;

import jakarta.ws.rs.ConstrainedTo;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.ClientResponseFilter;
import jakarta.ws.rs.client.RxInvokerProvider;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.DynamicFeature;
import jakarta.ws.rs.core.Configurable;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.FeatureContext;
import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.WriterInterceptor;

/** Properties and registered components of a client, an application or a single resource method. */
public final class Config implements Configuration {

	private static final Logger LOG = System.getLogger(Config.class.getName());

	private static final List<Class<?>> SERVER_CONTRACTS = List.of(ContainerRequestFilter.class,
			ContainerResponseFilter.class, DynamicFeature.class, ExceptionMapper.class, ParamConverterProvider.class,
			ContextValueProvider.class, InjectionProvider.class);
	private static final List<Class<?>> CLIENT_CONTRACTS = List.of(ClientRequestFilter.class, ClientResponseFilter.class,
			RxInvokerProvider.class);
	private static final List<Class<?>> COMMON_CONTRACTS = List.of(Feature.class, MessageBodyReader.class,
			MessageBodyWriter.class, ReaderInterceptor.class, WriterInterceptor.class, ContextResolver.class);

	/** Marks a priority which was not given, so that {@code @Priority} is used. */
	private static final int UNSET = -1;

	/** A component. The instance is {@code null} for a class which is not instantiated yet. */
	public record Registration(Class<?> type, Object instance, Map<Class<?>, Integer> contracts) {
	}

	private final RuntimeType runtimeType;
	/** A new object with every modification. */
	private Object version = new Object();
	private final Map<String, Object> properties = new HashMap<>();
	private final List<Registration> registrations = new ArrayList<>();
	private final Map<Class<?>, Object> created = new IdentityHashMap<>();
	private final Set<Registration> configuredFeatures = Collections.newSetFromMap(new IdentityHashMap<>());
	private final Set<Object> enabledFeatures = Collections.newSetFromMap(new IdentityHashMap<>());

	public Config(RuntimeType runtimeType) {
		this.runtimeType = runtimeType;
	}

	public Config(RuntimeType runtimeType, Configuration source) {
		this(runtimeType);
		if (source instanceof Config config) {
			properties.putAll(config.properties);
			version = config.version;
			registrations.addAll(config.registrations);
			created.putAll(config.created);
			configuredFeatures.addAll(config.configuredFeatures);
			enabledFeatures.addAll(config.enabledFeatures);
		} else if (source != null) {
			properties.putAll(source.getProperties());
			Set<Class<?>> done = new LinkedHashSet<>();
			for (Object instance : source.getInstances()) {
				done.add(instance.getClass());
				register(instance.getClass(), instance, source.getContracts(instance.getClass()));
			}
			for (Class<?> type : source.getClasses()) {
				if (done.add(type)) {
					register(type, null, source.getContracts(type));
				}
			}
		}
	}

	public static boolean isProvider(Class<?> type) {
		return !contractsOf(type).isEmpty();
	}

	private static Set<Class<?>> contractsOf(Class<?> type) {
		Set<Class<?>> result = new LinkedHashSet<>();
		for (List<Class<?>> contracts : List.of(COMMON_CONTRACTS, SERVER_CONTRACTS, CLIENT_CONTRACTS)) {
			for (Class<?> contract : contracts) {
				if (contract.isAssignableFrom(type)) {
					result.add(contract);
				}
			}
		}
		return result;
	}

	/** A configuration with the same content, but with a version of its own. */
	public Config detached() {
		Config result = new Config(runtimeType, this);
		result.version = new Object();
		return result;
	}

	private boolean usable(Class<?> contract) {
		return COMMON_CONTRACTS.contains(contract)
				|| (runtimeType == RuntimeType.SERVER ? SERVER_CONTRACTS : CLIENT_CONTRACTS).contains(contract);
	}

	/**
	 * Two configurations with the same version have the same content. As it is an object, something
	 * that belongs to a version can be forgotten together with the last configuration that has it.
	 */
	public Object version() {
		return version;
	}

	public void setProperty(String name, Object value) {
		version = new Object();
		if (value == null) {
			properties.remove(name);
		} else {
			properties.put(name, value);
		}
	}

	/** Registers like {@link Configurable}: invalid and repeated registrations are ignored with a warning. */
	public void register(Class<?> type, Object instance, Map<Class<?>, Integer> contracts) {
		if (isRegistered(type)) {
			LOG.log(Level.WARNING, "{0} is already registered, the registration is ignored", type.getName());
			return;
		}
		ConstrainedTo constraint = type.getAnnotation(ConstrainedTo.class);
		if (constraint != null && constraint.value() != runtimeType) {
			LOG.log(Level.WARNING, "{0} is constrained to {1}, the registration is ignored", type.getName(),
					constraint.value());
			return;
		}
		Map<Class<?>, Integer> valid = new LinkedHashMap<>();
		contracts.forEach((contract, priority) -> {
			if (!contract.isAssignableFrom(type)) {
				LOG.log(Level.WARNING, "{0} does not implement {1}, the contract is ignored", type.getName(),
						contract.getName());
			} else if (usable(contract)) {
				valid.put(contract, priority == UNSET ? Types.priority(type) : priority);
			}
		});
		if (valid.isEmpty()) {
			LOG.log(Level.WARNING, "{0} is not a provider for the {1} runtime, the registration is ignored",
					type.getName(), runtimeType);
			return;
		}
		version = new Object();
		registrations.add(new Registration(type, instance, valid));
	}

	/**
	 * Registers an instance for exactly the given contracts. Unlike in {@link Configurable} there
	 * can be several instances of a class, as two services may well have the same type.
	 */
	public void registerService(Object instance, Collection<Class<?>> contracts) {
		ConstrainedTo constraint = instance.getClass().getAnnotation(ConstrainedTo.class);
		if (constraint != null && constraint.value() != runtimeType) {
			return;
		}
		Map<Class<?>, Integer> valid = new LinkedHashMap<>();
		for (Class<?> contract : contracts) {
			if (usable(contract)) {
				valid.put(contract, Types.priority(instance.getClass()));
			}
		}
		if (!valid.isEmpty()) {
			version = new Object();
			registrations.add(new Registration(instance.getClass(), instance, valid));
		}
	}

	/** Runs all features, including those which are registered by features. */
	public void configureFeatures(Injector injector) {
		for (boolean found = true; found;) {
			found = false;
			for (Registration registration : List.copyOf(registrations)) {
				if (registration.contracts().containsKey(Feature.class) && configuredFeatures.add(registration)) {
					found = true;
					Feature feature = (Feature) instance(registration, injector);
					try {
						if (feature.configure(new Context(this))) {
							enabledFeatures.add(feature);
						}
					} catch (RuntimeException | LinkageError e) {
						throw new InvalidComponentException(feature, e);
					}
				}
			}
		}
	}

	/** The instance of a registration. Classes are instantiated once. */
	public Object instance(Registration registration, Injector injector) {
		if (registration.instance() != null) {
			if (created.putIfAbsent(registration.type(), registration.instance()) != registration.instance()) {
				injector.inject(registration.instance());
			}
			return registration.instance();
		}
		Object instance = created.get(registration.type());
		if (instance == null) {
			instance = injector.create(registration.type());
			created.put(registration.type(), instance);
		}
		return instance;
	}

	public List<Registration> registrations() {
		return registrations;
	}

	@Override
	public RuntimeType getRuntimeType() {
		return runtimeType;
	}

	@Override
	public Map<String, Object> getProperties() {
		return Collections.unmodifiableMap(properties);
	}

	@Override
	public Object getProperty(String name) {
		return properties.get(name);
	}

	@Override
	public Collection<String> getPropertyNames() {
		return Collections.unmodifiableSet(properties.keySet());
	}

	@Override
	public boolean isEnabled(Feature feature) {
		return enabledFeatures.contains(feature);
	}

	@Override
	public boolean isEnabled(Class<? extends Feature> type) {
		return enabledFeatures.stream().anyMatch(f -> f.getClass() == type);
	}

	@Override
	public boolean isRegistered(Object component) {
		return registrations.stream().anyMatch(r -> r.instance() != null && r.instance().equals(component));
	}

	@Override
	public boolean isRegistered(Class<?> type) {
		return registrations.stream().anyMatch(r -> r.type() == type);
	}

	@Override
	public Map<Class<?>, Integer> getContracts(Class<?> type) {
		for (Registration registration : registrations) {
			if (registration.type() == type) {
				return Collections.unmodifiableMap(registration.contracts());
			}
		}
		return Map.of();
	}

	@Override
	public Set<Class<?>> getClasses() {
		Set<Class<?>> result = new LinkedHashSet<>();
		registrations.stream().filter(r -> r.instance() == null).forEach(r -> result.add(r.type()));
		return Collections.unmodifiableSet(result);
	}

	@Override
	public Set<Object> getInstances() {
		Set<Object> result = new LinkedHashSet<>();
		registrations.stream().filter(r -> r.instance() != null).forEach(r -> result.add(r.instance()));
		return Collections.unmodifiableSet(result);
	}

	/** The registration methods of {@link Configurable} for a {@link Config}. */
	public abstract static class Base<C extends Configurable<C>> implements Configurable<C> {

		protected abstract Config config();

		protected abstract C self();

		@Override
		public Configuration getConfiguration() {
			return config();
		}

		@Override
		public C property(String name, Object value) {
			config().setProperty(name, value);
			return self();
		}

		@Override
		public C register(Class<?> type) {
			return register(type, UNSET);
		}

		@Override
		public C register(Class<?> type, int priority) {
			return add(type, null, priority, contractsOf(type));
		}

		@Override
		public C register(Class<?> type, Class<?>... contracts) {
			return add(type, null, UNSET, contracts == null ? List.of() : List.of(contracts));
		}

		@Override
		public C register(Class<?> type, Map<Class<?>, Integer> contracts) {
			config().register(type, null, contracts == null ? Map.of() : contracts);
			return self();
		}

		@Override
		public C register(Object component) {
			return register(component, UNSET);
		}

		@Override
		public C register(Object component, int priority) {
			return add(component.getClass(), component, priority, contractsOf(component.getClass()));
		}

		@Override
		public C register(Object component, Class<?>... contracts) {
			return add(component.getClass(), component, UNSET, contracts == null ? List.of() : List.of(contracts));
		}

		@Override
		public C register(Object component, Map<Class<?>, Integer> contracts) {
			config().register(component.getClass(), component, contracts == null ? Map.of() : contracts);
			return self();
		}

		private C add(Class<?> type, Object instance, int priority, Collection<Class<?>> contracts) {
			Map<Class<?>, Integer> priorities = new LinkedHashMap<>();
			contracts.forEach(c -> priorities.put(c, priority));
			config().register(type, instance, priorities);
			return self();
		}
	}

	/** Context for features and dynamic features. */
	public static final class Context extends Base<FeatureContext> implements FeatureContext {

		private final Config config;

		public Context(Config config) {
			this.config = config;
		}

		@Override
		protected Config config() {
			return config;
		}

		@Override
		protected FeatureContext self() {
			return this;
		}
	}
}
