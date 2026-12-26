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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.osgitech.sjrws.client.propertytypes.ClientWhiteboardConstants;
import org.eclipse.osgitech.sjrws.client.runtime.ClientFailure;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.eclipse.osgitech.sjrws.osgi.WhiteboardService.Properties;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.ClientResponseFilter;
import jakarta.ws.rs.client.RxInvokerProvider;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.WriterInterceptor;

/** Decides which extensions belong to a client. Only works on the properties of the services. */
final class ClientExtensions {

	private static final List<Class<?>> CONTRACTS = List.of(ClientRequestFilter.class, ClientResponseFilter.class,
			MessageBodyReader.class, MessageBodyWriter.class, ReaderInterceptor.class, WriterInterceptor.class,
			ContextResolver.class, Feature.class, RxInvokerProvider.class);

	/** A service at one point in time. */
	record Candidate(WhiteboardService service, Properties properties) {
	}

	/**
	 * The extensions of a client.
	 *
	 * @param selected best one first
	 * @param missing  requirements of the client without an extension
	 */
	record Selection(List<Candidate> selected, List<Filter> missing) {
	}

	private ClientExtensions() {
	}

	/** The types a client can use under which the service is registered. */
	static List<Class<?>> contracts(WhiteboardService service) {
		return CONTRACTS.stream().filter(c -> service.implementsType(c.getName())).toList();
	}

	/** @param failed snapshots of services which turned out not to work */
	static Selection select(ClientDefinition definition, Collection<WhiteboardService> services, Set<Properties> failed) {
		List<Candidate> result = new ArrayList<>();
		for (WhiteboardService service : services) {
			Properties properties = service.properties();
			if (!service.gone() && !failed.contains(properties) && isSelected(definition, properties)
					&& !contracts(service).isEmpty()) {
				result.add(new Candidate(service, properties));
			}
		}
		result.sort((a, b) -> Properties.ORDER.compare(a.properties(), b.properties()));
		Set<String> names = new HashSet<>();
		result.removeIf(c -> c.properties().text(JakartarsWhiteboardConstants.JAKARTA_RS_NAME) instanceof String name
				&& !names.add(name));
		while (result.removeIf(c -> !isSatisfied(c, definition.serviceProperties(), result))) {
			// the removed ones may have been required by others
		}
		List<Filter> missing = definition.required().stream()
				.filter(f -> result.stream().noneMatch(c -> f.matches(c.properties().values()))).toList();
		return new Selection(result, missing);
	}

	private static boolean isSelected(ClientDefinition definition, Properties properties) {
		for (Filter filter : definition.required()) {
			if (filter.matches(properties.values())) {
				return true;
			}
		}
		try {
			Filter filter = properties.anyFilter(ClientWhiteboardConstants.CLIENT_SELECT);
			return filter != null && filter.matches(definition.serviceProperties());
		} catch (InvalidSyntaxException e) {
			return false;
		}
	}

	/**
	 * Explains why a service which selects clients is not used.
	 *
	 * @return {@code null} if a client can use it
	 */
	static Failure problem(WhiteboardService service, Collection<ClientDefinition> clients) {
		Properties properties = service.properties();
		if (!properties.values().containsKey(ClientWhiteboardConstants.CLIENT_SELECT)) {
			return null;
		}
		try {
			Filter filter = properties.anyFilter(ClientWhiteboardConstants.CLIENT_SELECT);
			if (filter == null) {
				return new Failure(ClientFailure.VALIDATION_FAILED, ClientWhiteboardConstants.CLIENT_SELECT + " contains no filter");
			} else if (contracts(service).isEmpty()) {
				return new Failure(ClientFailure.NOT_AN_EXTENSION_TYPE,
						"it is not registered under a type which can extend a client, for example ClientRequestFilter");
			} else if (clients.stream().noneMatch(c -> isSelected(c, properties))) {
				return new Failure(ClientFailure.REQUIRED_CLIENT_UNAVAILABLE, "there is no client for " + filter);
			}
		} catch (InvalidSyntaxException e) {
			return new Failure(ClientFailure.VALIDATION_FAILED, "the filter " + e.getFilter() + " is not valid: " + e.getMessage());
		}
		return null;
	}

	private static boolean isSatisfied(Candidate candidate, Map<String, Object> client, List<Candidate> all) {
		for (String text : candidate.properties().texts(JakartarsWhiteboardConstants.JAKARTA_RS_EXTENSION_SELECT)) {
			Filter filter = filter(text);
			if (filter == null || !filter.matches(client)
					&& all.stream().noneMatch(c -> c != candidate && filter.matches(c.properties().values()))) {
				return false;
			}
		}
		return true;
	}

	/** @return {@code null} if there is no valid filter */
	private static Filter filter(String text) {
		try {
			return text == null ? null : FrameworkUtil.createFilter(text);
		} catch (InvalidSyntaxException e) {
			return null;
		}
	}
}
