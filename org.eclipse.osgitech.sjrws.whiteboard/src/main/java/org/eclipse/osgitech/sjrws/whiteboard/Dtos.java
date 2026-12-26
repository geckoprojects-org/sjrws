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
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.common.MediaTypes;
import org.eclipse.osgitech.sjrws.common.Types;
import org.eclipse.osgitech.sjrws.server.ResourceClass;
import org.eclipse.osgitech.sjrws.server.ResourceMethod;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Candidate;
import org.eclipse.osgitech.sjrws.whiteboard.Selection.Role;
import org.eclipse.osgitech.sjrws.runtime.dto.FailedApplicationMessageDTO;
import org.eclipse.osgitech.sjrws.runtime.dto.FailedExtensionMessageDTO;
import org.eclipse.osgitech.sjrws.runtime.dto.FailedResourceMessageDTO;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.dto.ServiceReferenceDTO;
import org.osgi.service.jakartars.runtime.dto.ApplicationDTO;
import org.osgi.service.jakartars.runtime.dto.BaseApplicationDTO;
import org.osgi.service.jakartars.runtime.dto.BaseDTO;
import org.osgi.service.jakartars.runtime.dto.ExtensionDTO;
import org.osgi.service.jakartars.runtime.dto.FailedApplicationDTO;
import org.osgi.service.jakartars.runtime.dto.FailedExtensionDTO;
import org.osgi.service.jakartars.runtime.dto.FailedResourceDTO;
import org.osgi.service.jakartars.runtime.dto.ResourceDTO;
import org.osgi.service.jakartars.runtime.dto.ResourceMethodInfoDTO;
import org.osgi.service.jakartars.runtime.dto.RuntimeDTO;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;

/** Describes the state of the whiteboard. DTOs are created for each caller, as anybody can change them. */
final class Dtos {

	private Dtos() {
	}

	static RuntimeDTO runtime(ServiceReference<?> reference, Selection selection, Collection<Deployment> deployments) {
		RuntimeDTO result = new RuntimeDTO();
		result.serviceDTO = reference == null ? null : reference.adapt(ServiceReferenceDTO.class);
		List<ApplicationDTO> applications = new ArrayList<>();
		for (Deployment deployment : deployments) {
			ApplicationDTO dto = application(deployment);
			if (dto.name.equals(JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION)) {
				result.defaultApplication = dto;
			} else {
				applications.add(dto);
			}
		}
		if (result.defaultApplication == null) {
			result.defaultApplication = new ApplicationDTO();
			result.defaultApplication.name = JakartarsWhiteboardConstants.JAKARTA_RS_DEFAULT_APPLICATION;
			result.defaultApplication.serviceId = -1;
			empty(result.defaultApplication, "/");
			result.defaultApplication.resourceMethods = new ResourceMethodInfoDTO[0];
		}
		result.applicationDTOs = applications.toArray(ApplicationDTO[]::new);
		result.failedApplicationDTOs = Stream.concat(selection.candidates.stream(), Stream.ofNullable(selection.implicitDefault))
				.filter(c -> c.role == Role.APPLICATION && c.failed()).map(Dtos::failedApplication)
				.toArray(FailedApplicationDTO[]::new);
		result.failedExtensionDTOs = selection.candidates.stream().filter(c -> c.role == Role.EXTENSION && c.failed())
				.map(Dtos::failedExtension).toArray(FailedExtensionDTO[]::new);
		result.failedResourceDTOs = selection.candidates.stream().filter(c -> c.role == Role.RESOURCE && c.failed())
				.map(Dtos::failedResource).toArray(FailedResourceDTO[]::new);
		return result;
	}

	private static <T extends BaseDTO> T base(T dto, Candidate candidate) {
		dto.name = candidate.name;
		dto.serviceId = candidate.properties.id();
		return dto;
	}

	private static void empty(BaseApplicationDTO dto, String base) {
		dto.base = base;
		dto.resourceDTOs = new ResourceDTO[0];
		dto.extensionDTOs = new ExtensionDTO[0];
	}

	private static FailedApplicationDTO failedApplication(Candidate candidate) {
		FailedApplicationMessageDTO result = base(new FailedApplicationMessageDTO(), candidate);
		String base = candidate.properties.text(JakartarsWhiteboardConstants.JAKARTA_RS_APPLICATION_BASE);
		empty(result, base == null ? "/" : base);
		result.failureReason = candidate.failure.reason();
		result.message = candidate.failure.message();
		return result;
	}

	private static FailedExtensionDTO failedExtension(Candidate candidate) {
		FailedExtensionMessageDTO result = base(new FailedExtensionMessageDTO(), candidate);
		result.extensionTypes = extensionTypes(candidate);
		result.failureReason = candidate.failure.reason();
		result.message = candidate.failure.message();
		return result;
	}

	private static FailedResourceDTO failedResource(Candidate candidate) {
		FailedResourceMessageDTO result = base(new FailedResourceMessageDTO(), candidate);
		result.failureReason = candidate.failure.reason();
		result.message = candidate.failure.message();
		return result;
	}

	private static String[] extensionTypes(Candidate candidate) {
		return Extensions.contracts(candidate.holder).stream().map(Class::getName).toArray(String[]::new);
	}

	private static ApplicationDTO application(Deployment deployment) {
		ApplicationDTO result = base(new ApplicationDTO(), deployment.target.application);
		result.base = deployment.target.base.isEmpty() ? "/" : deployment.target.base;
		result.resourceDTOs = deployment.target.resources.stream().map(r -> resource(deployment, r)).toArray(ResourceDTO[]::new);
		result.extensionDTOs = deployment.target.extensions.stream().map(e -> extension(deployment, e))
				.toArray(ExtensionDTO[]::new);
		result.resourceMethods = deployment.ownModels().stream().flatMap(Dtos::methods).toArray(ResourceMethodInfoDTO[]::new);
		return result;
	}

	private static ResourceDTO resource(Deployment deployment, Candidate candidate) {
		ResourceDTO result = base(new ResourceDTO(), candidate);
		result.resourceMethods = methods(deployment.model(candidate)).toArray(ResourceMethodInfoDTO[]::new);
		return result;
	}

	private static Stream<ResourceMethodInfoDTO> methods(ResourceClass model) {
		return Stream.concat(model.resourceMethods().stream(), model.subResourceMethods().stream())
				.filter(m -> m.httpMethod() != null).map(m -> method(model, m));
	}

	private static ResourceMethodInfoDTO method(ResourceClass resource, ResourceMethod method) {
		ResourceMethodInfoDTO result = new ResourceMethodInfoDTO();
		result.method = method.httpMethod();
		result.path = path(resource.pattern().template(), method.pattern().template());
		result.consumingMimeType = array(method.consumes(), MediaTypes::toString);
		result.producingMimeType = array(method.produces(), MediaTypes::toString);
		result.nameBindings = array(method.nameBindings(), Class::getName);
		return result;
	}

	private static String path(String resource, String method) {
		String separator = method.isEmpty() || resource.endsWith("/") || method.startsWith("/") ? "" : "/";
		return resource + separator + method;
	}

	/** {@code null} if there are no values, as the DTOs define it. */
	private static <T> String[] array(List<T> values, Function<T, String> name) {
		return values.isEmpty() ? null : values.stream().map(name).toArray(String[]::new);
	}

	private static ExtensionDTO extension(Deployment deployment, Candidate candidate) {
		Class<?> type = deployment.instance(candidate).getClass();
		ExtensionDTO result = base(new ExtensionDTO(), candidate);
		result.extensionTypes = extensionTypes(candidate);
		Consumes consumes = type.getAnnotation(Consumes.class);
		Produces produces = type.getAnnotation(Produces.class);
		result.consumes = consumes == null ? null : consumes.value().clone();
		result.produces = produces == null ? null : produces.value().clone();
		List<String> bindings = Types.nameBindings(type.getAnnotations()).stream().map(Class::getName).toList();
		if (!bindings.isEmpty()) {
			result.nameBindings = bindings.toArray(String[]::new);
			result.filteredByName = deployment.target.resources.stream().map(r -> Map.entry(r, deployment.model(r)))
					.filter(e -> bound(e.getValue(), bindings)).map(e -> resource(deployment, e.getKey()))
					.toArray(ResourceDTO[]::new);
		}
		return result;
	}

	private static boolean bound(ResourceClass resource, List<String> bindings) {
		return Stream.concat(resource.resourceMethods().stream(), resource.subResourceMethods().stream())
				.anyMatch(m -> m.nameBindings().stream().map(Class::getName).toList().containsAll(bindings));
	}
}
