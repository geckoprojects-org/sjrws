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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.gecko.sjrws.osgi.WhiteboardService;
import org.gecko.sjrws.osgi.WhiteboardService.Properties;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.DynamicFeature;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Feature;

/**
 * Decides which services belong to which application. Only works on the properties, so it neither
 * calls the framework nor the services.
 */
final class Selection {

	private static final Filter DEFAULT_APPLICATION = filter(
			'(' + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + '=' + JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION + ')');

	enum Role {
		APPLICATION, EXTENSION, RESOURCE
	}

	/**
	 * Why a service is not used.
	 *
	 * @param reason  one of the constants in {@link DTOConstants}
	 * @param message for a person, completes the sentence "The service is not available: ..."
	 * @param cause   can be {@code null}
	 */
	record Failure(int reason, String message, Throwable cause) {

		Failure(int reason, String message) {
			this(reason, message, null);
		}

		/** Whether it is the service itself that is broken, and not something else that is missing. */
		boolean isBroken() {
			return reason == DTOConstants.FAILURE_REASON_SERVICE_NOT_GETTABLE
					|| reason == DTOConstants.FAILURE_REASON_VALIDATION_FAILED;
		}

		boolean isSame(Failure other) {
			return other != null && reason == other.reason && message.equals(other.message);
		}
	}

	/** A service in one of its roles. The holder is {@code null} for the implicit default application. */
	static final class Candidate {
		final WhiteboardService holder;
		final Properties properties;
		final Role role;
		/** The properties including the name, which can be generated. */
		final Map<String, Object> selectable;
		final String name;
		/** {@code null} if there is none. */
		Failure failure;
		/** Whether the application is not available because of a broken filter. */
		boolean locked;
		/** {@code null} if it is not valid. */
		private Filter applicationSelect;
		private List<Filter> extensionSelect = List.of();
		/** What is missing in the last application that was tried. */
		private Failure incomplete;

		Candidate(WhiteboardService holder, Properties properties, Role role) {
			this.holder = holder;
			this.properties = properties;
			this.role = role;
			String given = properties.text(JakartarsWhiteboardConstants.JAKARTA_RS_NAME);
			this.name = given == null ? "." + properties.id() : given;
			this.selectable = ignoringCase(properties.values());
			selectable.put(JakartarsWhiteboardConstants.JAKARTA_RS_NAME, name);
			boolean defaultApplication = role == Role.APPLICATION
					&& JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION.equals(given);
			if (given != null && given.startsWith(".") && !defaultApplication) {
				failure = new Failure(DTOConstants.FAILURE_REASON_VALIDATION_FAILED,
						"the name " + given + " is not allowed, only generated names start with a dot");
			}
			try {
				Filter select = properties.anyFilter(JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_SELECT);
				applicationSelect = select == null ? DEFAULT_APPLICATION : select;
				List<String> selects = properties.texts(JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION_SELECT);
				if (!selects.isEmpty()) {
					extensionSelect = new ArrayList<>(selects.size());
					for (String s : selects) {
						extensionSelect.add(FrameworkUtil.createFilter(s));
					}
				}
			} catch (InvalidSyntaxException e) {
				failure = invalidFilter(e);
			}
		}

		boolean failed() {
			return failure != null;
		}

		/** For messages, for example {@code extension "auth" (service 87, bundle com.example.auth)}. */
		@Override
		public String toString() {
			return role.name().toLowerCase(Locale.ROOT) + " \"" + name + '"' + (holder == null ? "" : " (" + holder + ')');
		}

		/** An application must not be reachable without its filters. A feature can register some. */
		private boolean isFilter() {
			return role == Role.EXTENSION && (holder.implementsType(ContainerRequestFilter.class.getName())
					|| holder.implementsType(DynamicFeature.class.getName()) || holder.implementsType(Feature.class.getName()));
		}
	}

	/** An application with everything that belongs to it. */
	static final class Target {
		final Candidate application;
		final String base;
		final List<Candidate> extensions = new ArrayList<>();
		final List<Candidate> resources = new ArrayList<>();

		Target(Candidate application, String base) {
			this.application = application;
			this.base = base;
		}

		/**
		 * Identifies the content. Properties are never equal for different modifications, so a
		 * deployment with an equal key does not have to be replaced.
		 */
		List<Object> key() {
			List<Object> result = new ArrayList<>(3 + 2 * (extensions.size() + resources.size()));
			result.add(base);
			add(result, List.of(application));
			result.add(extensions.size());
			add(result, extensions);
			add(result, resources);
			return result;
		}

		private static void add(List<Object> key, List<Candidate> candidates) {
			for (Candidate candidate : candidates) {
				key.add(candidate.holder == null ? "" : candidate.holder);
				key.add(candidate.holder == null ? "" : candidate.properties);
			}
		}
	}

	/** Reads a service, which is only possible outside of this class. */
	interface Inspector {

		/** The base path of an application including its {@code @ApplicationPath}, {@code null} if it is not valid. */
		String base(Candidate application);

		/**
		 * A failure which was found by an earlier attempt to use the service, {@code null} if there is none.
		 * Also called for the implicit default application.
		 */
		Failure failure(Candidate candidate);
	}

	/** For the time in which there is no server. */
	private static final Inspector NOTHING = new Inspector() {

		@Override
		public String base(Candidate application) {
			return "";
		}

		@Override
		public Failure failure(Candidate candidate) {
			return null;
		}
	};

	final List<Candidate> candidates = new ArrayList<>();
	final List<Target> targets = new ArrayList<>();
	/** The implicit default application, even if it is shadowed. {@code null} if it is replaced by a service. */
	Candidate implicitDefault;

	/**
	 * @param holders services in any order
	 * @param runtimeProperties properties of the runtime service
	 */
	Selection(Collection<WhiteboardService> holders, Map<String, Object> runtimeProperties, Inspector inspector) {
		Map<String, Object> runtime = ignoringCase(runtimeProperties);
		for (WhiteboardService holder : holders) {
			Properties properties = holder.properties();
			if (!holder.gone() && targets(properties, runtime)) {
				addRoles(holder, properties);
			}
		}
		candidates.sort(Comparator.comparing(c -> c.properties, Properties.ORDER));
		checkNames();
		for (Candidate candidate : candidates) {
			if (!candidate.failed()) {
				candidate.failure = inspector.failure(candidate);
			}
		}
		selectApplications(inspector);
		assign();
		for (Target target : targets) {
			resolve(target, runtime);
		}
		targets.removeIf(t -> t.application.failed());
		findUnused();
	}

	/** Filters ignore the case of the names of service properties, but not of the keys of a map. */
	private static Map<String, Object> ignoringCase(Map<String, Object> properties) {
		Map<String, Object> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		result.putAll(properties);
		return result;
	}

	/** Whether the services, their properties and the failures are the same. */
	boolean isSame(Selection other) {
		if (candidates.size() != other.candidates.size()) {
			return false;
		}
		for (int i = 0; i < candidates.size(); i++) {
			Candidate a = candidates.get(i);
			Candidate b = other.candidates.get(i);
			if (a.properties != b.properties || a.role != b.role || !(a.failure == null ? b.failure == null : a.failure.isSame(b.failure))) {
				return false;
			}
		}
		return true;
	}

	/** Without any service. */
	static Selection empty() {
		return new Selection(List.of(), Map.of(), NOTHING);
	}

	/** The filter can be wrong, then the service is reported as a failure. */
	private static boolean targets(Properties properties, Map<String, Object> runtime) {
		String target = properties.text(JakartarsWhiteboardConstants.JAKARTA_RS_WHITEBOARD_TARGET);
		try {
			return target == null || FrameworkUtil.createFilter(target).matches(runtime);
		} catch (InvalidSyntaxException e) {
			return true;
		}
	}

	private void addRoles(WhiteboardService holder, Properties properties) {
		List<Candidate> roles = new ArrayList<>(1);
		if (holder.implementsType(Application.class.getName())
				&& properties.values().containsKey(JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_BASE)) {
			roles.add(new Candidate(holder, properties, Role.APPLICATION));
		}
		if (properties.flag(JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION)) {
			Candidate extension = new Candidate(holder, properties, Role.EXTENSION);
			if (Extensions.contracts(holder).isEmpty()) {
				extension.failure = new Failure(DTOConstants.FAILURE_REASON_NOT_AN_EXTENSION_TYPE,
						"it is not registered under a type of an extension, for example ContainerRequestFilter");
			}
			roles.add(extension);
		}
		if (properties.flag(JakartarsWhiteboardConstants.JAKARTA_RS_RESOURCE)) {
			roles.add(new Candidate(holder, properties, Role.RESOURCE));
		}
		String target = properties.text(JakartarsWhiteboardConstants.JAKARTA_RS_WHITEBOARD_TARGET);
		if (target != null) {
			try {
				FrameworkUtil.createFilter(target);
			} catch (InvalidSyntaxException e) {
				roles.forEach(c -> c.failure = invalidFilter(e));
			}
		}
		candidates.addAll(roles);
	}

	/** Names are unique among all services of the whiteboard, chapter 151.3. */
	private void checkNames() {
		Map<String, WhiteboardService> names = new HashMap<>();
		for (Candidate candidate : candidates) {
			if (!candidate.failed()) {
				WhiteboardService owner = names.putIfAbsent(candidate.name, candidate.holder);
				if (owner != null && owner != candidate.holder) {
					candidate.failure = new Failure(DTOConstants.FAILURE_REASON_DUPLICATE_NAME,
							"its name is already used by " + owner);
				}
			}
		}
	}

	private void selectApplications(Inspector inspector) {
		Map<String, Candidate> bases = new HashMap<>();
		boolean replaced = false;
		for (Candidate candidate : candidates) {
			if (candidate.role != Role.APPLICATION) {
				continue;
			}
			if (candidate.failed() && candidate.failure.reason() == DTOConstants.FAILURE_REASON_DUPLICATE_NAME) {
				continue;
			}
			replaced |= candidate.name.equals(JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION);
			// an application shadows others even if it cannot be used itself, chapter 151.6.1
			String base = inspector.base(candidate);
			if (base == null) {
				// it has no path which it could take from others
				continue;
			}
			Candidate other = bases.putIfAbsent(base, candidate);
			if (other != null) {
				if (!candidate.failed()) {
					candidate.failure = shadowed(base, other);
				}
			} else if (!candidate.failed()) {
				targets.add(new Target(candidate, base));
			}
		}
		if (!replaced) {
			Map<String, Object> properties = Map.of(JakartarsWhiteboardConstants.JAKARTA_RS_NAME,
					JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION);
			implicitDefault = new Candidate(null, new Properties(properties, -1, Integer.MIN_VALUE), Role.APPLICATION);
			Candidate other = bases.get("");
			if (other != null) {
				implicitDefault.failure = shadowed("", other);
			} else {
				implicitDefault.failure = inspector.failure(implicitDefault);
				if (!implicitDefault.failed()) {
					targets.add(new Target(implicitDefault, ""));
				}
			}
		}
	}

	private static Failure shadowed(String base, Candidate other) {
		return new Failure(DTOConstants.FAILURE_REASON_SHADOWED_BY_OTHER_SERVICE,
				"the path " + (base.isEmpty() ? "/" : base) + " is already used by " + other);
	}

	private static Failure invalidFilter(InvalidSyntaxException e) {
		return new Failure(DTOConstants.FAILURE_REASON_VALIDATION_FAILED,
				"the filter " + e.getFilter() + " is not valid: " + e.getMessage());
	}

	private void assign() {
		for (Candidate candidate : candidates) {
			if (candidate.role == Role.APPLICATION) {
				continue;
			}
			if (candidate.failed()) {
				// whatever the reason is, also a name which another service took
				if (candidate.isFilter()) {
					lock(candidate);
				}
				continue;
			}
			boolean found = false;
			for (Target target : targets) {
				if (candidate.applicationSelect.matches(target.application.selectable)) {
					found = true;
					(candidate.role == Role.EXTENSION ? target.extensions : target.resources).add(candidate);
				}
			}
			if (!found) {
				candidate.failure = new Failure(DTOConstants.FAILURE_REASON_REQUIRED_APPLICATION_UNAVAILABLE,
						"there is no application for " + candidate.applicationSelect);
			}
		}
	}

	/** Without the filter, the application could be reachable without a login, for example. Security wins over availability. */
	private void lock(Candidate filter) {
		if (filter.applicationSelect == null) {
			// nobody knows for which application it was meant, this is reported for the filter
			return;
		}
		for (Target target : targets) {
			Candidate application = target.application;
			if (!application.failed() && filter.applicationSelect.matches(application.selectable)) {
				lock(application, filter, filter.failure);
			}
		}
	}

	private static void lock(Candidate application, Candidate filter, Failure reason) {
		application.locked = true;
		application.failure = new Failure(DTOConstants.FAILURE_REASON_REQUIRED_EXTENSIONS_UNAVAILABLE,
				"it is locked, because it would run without the " + filter + ", which cannot be used: " + reason.message()
						+ ". Repair or remove this extension.");
	}

	/** Removes everything whose required extensions are missing, until all requirements are satisfied. */
	private static void resolve(Target target, Map<String, Object> runtime) {
		for (boolean changed = true; changed;) {
			// the removed ones may have been required by others
			changed = target.extensions.removeIf(e -> isIncomplete(e, target, runtime));
		}
		target.resources.removeIf(r -> isIncomplete(r, target, runtime));
		Filter missing = missing(target.application, target, runtime);
		if (missing != null && !target.application.failed()) {
			target.application.failure = missingExtension(target, missing);
		}
	}

	private static boolean isIncomplete(Candidate candidate, Target target, Map<String, Object> runtime) {
		Filter missing = missing(candidate, target, runtime);
		if (missing != null) {
			// only a failure if there is no other application, see findUnused
			candidate.incomplete = missingExtension(target, missing);
			if (candidate.isFilter() && !target.application.failed()) {
				lock(target.application, candidate, candidate.incomplete);
			}
		}
		return missing != null;
	}

	private static Failure missingExtension(Target target, Filter missing) {
		return new Failure(DTOConstants.FAILURE_REASON_REQUIRED_EXTENSIONS_UNAVAILABLE,
				"the " + target.application + " has no extension for " + missing);
	}

	/** @return the first requirement which is not satisfied, {@code null} if there is none */
	private static Filter missing(Candidate candidate, Target target, Map<String, Object> runtime) {
		for (Filter filter : candidate.extensionSelect) {
			if (!filter.matches(runtime) && !filter.matches(target.application.selectable)
					&& target.extensions.stream().noneMatch(e -> e != candidate && filter.matches(e.selectable))) {
				return filter;
			}
		}
		return null;
	}

	private void findUnused() {
		Set<Candidate> used = Collections.newSetFromMap(new IdentityHashMap<>());
		for (Target target : targets) {
			used.addAll(target.extensions);
			used.addAll(target.resources);
		}
		for (Candidate candidate : candidates) {
			if (candidate.role != Role.APPLICATION && !candidate.failed() && !used.contains(candidate)) {
				candidate.failure = candidate.incomplete != null ? candidate.incomplete
						: new Failure(DTOConstants.FAILURE_REASON_REQUIRED_EXTENSIONS_UNAVAILABLE,
								"the application for " + candidate.applicationSelect + " is not available itself");
			}
		}
	}

	private static Filter filter(String text) {
		try {
			return FrameworkUtil.createFilter(text);
		} catch (InvalidSyntaxException e) {
			throw new IllegalStateException(e);
		}
	}
}
