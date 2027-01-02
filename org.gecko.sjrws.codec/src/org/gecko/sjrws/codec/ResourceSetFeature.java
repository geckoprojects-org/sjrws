/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.codec;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.fennec.codec.rest.jakartas.spi.ResourceSetProvider;
import org.gecko.sjrws.spi.ContextValueProvider;
import org.osgi.annotation.bundle.Capability;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.component.annotations.ReferencePolicyOption;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsExtension;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;

import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.FeatureContext;

/**
 * Supplies the {@link ResourceSet} of a request with {@code @Context}. The readers and writers of Fennec Codec need it,
 * they are in {@code org.eclipse.fennec.codec.rest.base}, whose README describes what is expected here.
 */
@Component(service = Feature.class)
@JakartarsExtension
@JakartarsName(ResourceSetFeature.NAME)
@JakartarsApplicationSelect("(|(emf=true)(osgi.jakartars.name=.default))")
@Capability(namespace = "fennec.codec.rest", name = "resourceset", version = "1.0.0")
public final class ResourceSetFeature implements Feature {

	/** The same name as in the bundle for Jersey, so that applications which require this extension find it. */
	static final String NAME = "CodecResourceSetFeature";

	private final AtomicReference<ResourceSetProvider> provider = new AtomicReference<>();

	// dynamic, because the whiteboard keeps this object as long as the application exists
	@Reference(policy = ReferencePolicy.DYNAMIC, policyOption = ReferencePolicyOption.GREEDY)
	void bindProvider(ResourceSetProvider service) {
		provider.set(service);
	}

	void unbindProvider(ResourceSetProvider service) {
		// with a greedy reference the better service is bound before
		provider.compareAndSet(service, null);
	}

	@Override
	public boolean configure(FeatureContext context) {
		context.register(new ResourceSets());
		return true;
	}

	/** Returns each {@link ResourceSet} to the provider which has created it, even if there is another one meanwhile. */
	private final class ResourceSets implements ContextValueProvider<ResourceSet> {

		private final Map<ContainerRequestContext, ResourceSetProvider> used = new ConcurrentHashMap<>();

		@Override
		public Class<ResourceSet> type() {
			return ResourceSet.class;
		}

		@Override
		public ResourceSet create(ContainerRequestContext request) {
			ResourceSetProvider current = provider.get();
			if (current == null) {
				throw new ServiceUnavailableException("No ResourceSetProvider is available");
			}
			ResourceSet resourceSet = current.getResourceSet(request);
			used.put(request, current);
			return resourceSet;
		}

		@Override
		public void release(ResourceSet resourceSet, ContainerRequestContext request) {
			ResourceSetProvider creator = used.remove(request);
			if (creator != null) {
				creator.releaseResourceSet(resourceSet, request);
			}
		}
	}
}
