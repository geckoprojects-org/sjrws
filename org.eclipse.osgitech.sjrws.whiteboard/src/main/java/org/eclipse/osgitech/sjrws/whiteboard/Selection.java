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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService.Properties;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.service.jakartars.runtime.dto.DTOConstants;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.core.Application;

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

	/** A service in one of its roles. The holder is {@code null} for the implicit default application. */
	static final class Candidate {
		final WhiteboardService holder;
		final Properties properties;
		final Role role;
		/** The properties including the name, which can be generated. */
		final Map<String, Object> selectable;
		final String name;
		/** One of the constants in {@link DTOConstants}, -1 if there is no failure. */
		int failure = -1;
		private Filter applicationSelect = DEFAULT_APPLICATION;
		private List<Filter> extensionSelect = List.of();

		Candidate(WhiteboardService holder, Properties properties, Role role) {
			this.holder = holder;
			this.properties = properties;
			this.role = role;
			String given = properties.text(JakartarsWhiteboardConstants.JAKARTA_RS_NAME);
			this.name = given == null ? "." + properties.id() : given;
			this.selectable = new HashMap<>(properties.values());
			selectable.put(JakartarsWhiteboardConstants.JAKARTA_RS_NAME, name);
			boolean defaultApplication = role == Role.APPLICATION
					&& JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION.equals(given);
			if (given != null && given.startsWith(".") && !defaultApplication) {
				failure = DTOConstants.FAILURE_REASON_VALIDATION_FAILED;
			}
			try {
				String select = properties.text(JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_SELECT);
				if (select != null) {
					applicationSelect = FrameworkUtil.createFilter(select);
				}
				List<String> selects = properties.texts(JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION_SELECT);
				if (!selects.isEmpty()) {
					extensionSelect = new ArrayList<>(selects.size());
					for (String s : selects) {
						extensionSelect.add(FrameworkUtil.createFilter(s));
					}
				}
			} catch (InvalidSyntaxException e) {
				failure = DTOConstants.FAILURE_REASON_VALIDATION_FAILED;
			}
		}

		boolean failed() {
			return failure >= 0;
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

		/** The base path of an application including its {@code @ApplicationPath}, only called if the service can be used. */
		String base(Candidate application);

		/** A failure which was found by an earlier attempt to use the service, -1 if there is none. */
		int failure(Candidate candidate);
	}

	final List<Candidate> candidates = new ArrayList<>();
	final List<Target> targets = new ArrayList<>();
	/** The implicit default application, even if it is shadowed. {@code null} if it is replaced by a service. */
	Candidate implicitDefault;

	/**
	 * @param holders services in any order
	 * @param runtime properties of the runtime service
	 */
	Selection(Collection<WhiteboardService> holders, Map<String, Object> runtime, Inspector inspector) {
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

	/** Whether the services, their properties and the failures are the same. */
	boolean isSame(Selection other) {
		if (candidates.size() != other.candidates.size()) {
			return false;
		}
		for (int i = 0; i < candidates.size(); i++) {
			Candidate a = candidates.get(i);
			Candidate b = other.candidates.get(i);
			if (a.properties != b.properties || a.role != b.role || a.failure != b.failure) {
				return false;
			}
		}
		return true;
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
				extension.failure = DTOConstants.FAILURE_REASON_NOT_AN_EXTENSION_TYPE;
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
				roles.forEach(c -> c.failure = DTOConstants.FAILURE_REASON_VALIDATION_FAILED);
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
					candidate.failure = DTOConstants.FAILURE_REASON_DUPLICATE_NAME;
				}
			}
		}
	}

	private void selectApplications(Inspector inspector) {
		Set<String> bases = new HashSet<>();
		boolean replaced = false;
		for (Candidate candidate : candidates) {
			if (candidate.role != Role.APPLICATION) {
				continue;
			}
			if (candidate.failure == DTOConstants.FAILURE_REASON_DUPLICATE_NAME) {
				continue;
			}
			replaced |= candidate.name.equals(JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION);
			// an application shadows others even if it cannot be used itself, chapter 151.6.1
			String base = inspector.base(candidate);
			if (!bases.add(base)) {
				if (!candidate.failed()) {
					candidate.failure = DTOConstants.FAILURE_REASON_SHADOWED_BY_OTHER_SERVICE;
				}
			} else if (!candidate.failed()) {
				targets.add(new Target(candidate, base));
			}
		}
		if (!replaced) {
			Map<String, Object> properties = Map.of(JakartarsWhiteboardConstants.JAKARTA_RS_NAME,
					JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION);
			implicitDefault = new Candidate(null, new Properties(properties, -1, Integer.MIN_VALUE), Role.APPLICATION);
			if (bases.add("")) {
				targets.add(new Target(implicitDefault, ""));
			} else {
				implicitDefault.failure = DTOConstants.FAILURE_REASON_SHADOWED_BY_OTHER_SERVICE;
			}
		}
	}

	private void assign() {
		for (Candidate candidate : candidates) {
			if (candidate.role == Role.APPLICATION || candidate.failed()) {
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
				candidate.failure = DTOConstants.FAILURE_REASON_REQUIRED_APPLICATION_UNAVAILABLE;
			}
		}
	}

	/** Removes everything whose required extensions are missing, until all requirements are satisfied. */
	private static void resolve(Target target, Map<String, Object> runtime) {
		while (target.extensions.removeIf(e -> !satisfied(e, target, runtime))) {
			// the removed ones may have been required by others
		}
		target.resources.removeIf(r -> !satisfied(r, target, runtime));
		if (!satisfied(target.application, target, runtime)) {
			target.application.failure = DTOConstants.FAILURE_REASON_REQUIRED_EXTENSIONS_UNAVAILABLE;
		}
	}

	private static boolean satisfied(Candidate candidate, Target target, Map<String, Object> runtime) {
		for (Filter filter : candidate.extensionSelect) {
			if (!filter.matches(runtime) && !filter.matches(target.application.selectable)
					&& target.extensions.stream().noneMatch(e -> e != candidate && filter.matches(e.selectable))) {
				return false;
			}
		}
		return true;
	}

	private void findUnused() {
		Set<Candidate> used = Collections.newSetFromMap(new IdentityHashMap<>());
		for (Target target : targets) {
			used.addAll(target.extensions);
			used.addAll(target.resources);
		}
		for (Candidate candidate : candidates) {
			if (candidate.role != Role.APPLICATION && !candidate.failed() && !used.contains(candidate)) {
				candidate.failure = DTOConstants.FAILURE_REASON_REQUIRED_EXTENSIONS_UNAVAILABLE;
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
