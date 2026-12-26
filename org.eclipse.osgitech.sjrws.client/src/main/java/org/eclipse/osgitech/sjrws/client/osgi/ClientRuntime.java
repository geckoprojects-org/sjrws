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

import java.util.Hashtable;
import java.util.List;
import java.util.Map;

import org.eclipse.osgitech.sjrws.client.runtime.ClientDTO;
import org.eclipse.osgitech.sjrws.client.runtime.ClientExtensionDTO;
import org.eclipse.osgitech.sjrws.client.runtime.ClientRuntimeDTO;
import org.eclipse.osgitech.sjrws.client.runtime.FailedClientDTO;
import org.eclipse.osgitech.sjrws.client.runtime.FailedClientExtensionDTO;
import org.eclipse.osgitech.sjrws.client.runtime.JakartarsClientRuntime;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.framework.dto.ServiceReferenceDTO;

/** Publishes the state of the clients. */
final class ClientRuntime implements JakartarsClientRuntime {

	private record State(List<ClientDTO> clients, List<FailedClientDTO> failedClients,
			List<FailedClientExtensionDTO> failedExtensions) {
	}

	private final BundleContext context;
	private volatile State state;
	private volatile ServiceRegistration<JakartarsClientRuntime> registration;
	private long changes;

	ClientRuntime(BundleContext context) {
		this.context = context;
	}

	/** Only called by one thread. The service only changes if the state does. */
	void publish(List<ClientDTO> clients, List<FailedClientDTO> failedClients, List<FailedClientExtensionDTO> failedExtensions) {
		State next = new State(clients, failedClients, failedExtensions);
		State previous = state;
		// a DTO has no equals, but its text contains all values
		if (previous != null && previous.toString().equals(next.toString())) {
			return;
		}
		state = next;
		Hashtable<String, Object> properties = new Hashtable<>(Map.of(Constants.SERVICE_CHANGECOUNT, changes++));
		if (registration == null) {
			registration = context.registerService(JakartarsClientRuntime.class, this, properties);
		} else {
			registration.setProperties(properties);
		}
	}

	void close() {
		ServiceRegistration<JakartarsClientRuntime> current = registration;
		if (current != null) {
			registration = null;
			try {
				current.unregister();
			} catch (IllegalStateException e) {
				// already done by the framework
			}
		}
	}

	/** Everybody can change a DTO, so each caller gets copies. */
	@Override
	public ClientRuntimeDTO getRuntimeDTO() {
		State current = state;
		ServiceRegistration<JakartarsClientRuntime> own = registration;
		ClientRuntimeDTO result = new ClientRuntimeDTO();
		result.serviceDTO = own == null ? null : own.getReference().adapt(ServiceReferenceDTO.class);
		result.clientDTOs = current.clients().stream().map(ClientRuntime::copy).toArray(ClientDTO[]::new);
		result.failedClientDTOs = current.failedClients().stream().map(ClientRuntime::copy).toArray(FailedClientDTO[]::new);
		result.failedExtensionDTOs = current.failedExtensions().stream().map(ClientRuntime::copy)
				.toArray(FailedClientExtensionDTO[]::new);
		return result;
	}

	private static ClientDTO copy(ClientDTO client) {
		ClientDTO result = new ClientDTO();
		result.name = client.name;
		result.serviceId = client.serviceId;
		result.extensionDTOs = new ClientExtensionDTO[client.extensionDTOs.length];
		for (int i = 0; i < result.extensionDTOs.length; i++) {
			result.extensionDTOs[i] = copy(client.extensionDTOs[i], new ClientExtensionDTO());
		}
		return result;
	}

	private static <T extends ClientExtensionDTO> T copy(ClientExtensionDTO extension, T result) {
		result.name = extension.name;
		result.serviceId = extension.serviceId;
		result.extensionTypes = extension.extensionTypes.clone();
		return result;
	}

	private static FailedClientExtensionDTO copy(FailedClientExtensionDTO extension) {
		FailedClientExtensionDTO result = copy(extension, new FailedClientExtensionDTO());
		result.failureReason = extension.failureReason;
		result.message = extension.message;
		return result;
	}

	private static FailedClientDTO copy(FailedClientDTO client) {
		FailedClientDTO result = new FailedClientDTO();
		result.name = client.name;
		result.pid = client.pid;
		result.failureReason = client.failureReason;
		result.message = client.message;
		result.unsatisfiedFilters = client.unsatisfiedFilters.clone();
		return result;
	}
}
