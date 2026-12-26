/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.codec.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.fennec.codec.rest.jakartas.spi.ResourceSetProvider;
import org.eclipse.fennec.emf.osgi.ResourceSetFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;

/** EMF objects as entities, without Jersey and HK2. */
@Timeout(30)
class CodecTest {

	private static final String XMI = "application/xmi";
	private static final String JSON = "application/json";

	@Path("codec")
	public static class PackageResource {

		@Context
		ResourceSet resourceSet;

		@GET
		@Path("one")
		@Produces({ XMI, JSON })
		public EPackage one() {
			return ePackage("first");
		}

		@GET
		@Path("list")
		@Produces(XMI)
		public List<EPackage> list() {
			return List.of(ePackage("first"), ePackage("second"));
		}

		@GET
		@Path("empty")
		@Produces(XMI)
		public List<EObject> empty() {
			return List.of();
		}

		@POST
		@Path("name")
		@Consumes({ XMI, JSON })
		@Produces("text/plain")
		public String name(EPackage ePackage) {
			return ePackage.getName();
		}

		@GET
		@Path("fail")
		@Produces(XMI)
		public EPackage fail() {
			resourceSet.getResources();
			throw new IllegalStateException("test");
		}
	}

	private static EPackage ePackage(String name) {
		EPackage result = EcoreFactory.eINSTANCE.createEPackage();
		result.setName(name);
		result.setNsURI("http://example.org/" + name);
		return result;
	}

	/** Counts the resource sets in use. */
	private static final class CountingProvider implements ResourceSetProvider {

		private final ResourceSetFactory factory;
		final AtomicInteger created = new AtomicInteger();
		final AtomicInteger released = new AtomicInteger();

		CountingProvider(ResourceSetFactory factory) {
			this.factory = factory;
		}

		@Override
		public ResourceSet getResourceSet(ContainerRequestContext request) {
			created.incrementAndGet();
			return factory.createResourceSet();
		}

		@Override
		public void releaseResourceSet(ResourceSet resourceSet, ContainerRequestContext request) {
			released.incrementAndGet();
		}
	}

	@InjectBundleContext
	BundleContext context;

	@InjectService(timeout = 5000)
	ResourceSetFactory factory;

	private final HttpClient http = HttpClient.newHttpClient();
	private CountingProvider provider;
	private ServiceRegistration<?> resource;
	private ServiceRegistration<?> providerRegistration;
	private String endpoint;

	@BeforeEach
	void start() throws Exception {
		provider = new CountingProvider(factory);
		providerRegistration = context.registerService(ResourceSetProvider.class, provider,
				new Hashtable<>(Map.of("service.ranking", 100)));
		resource = context.registerService(PackageResource.class, new PackageResource(),
				new Hashtable<>(Map.of("osgi.jakartars.resource", true)));
		ServiceReference<JakartarsServiceRuntime> runtime = null;
		for (int i = 0; i < 1000 && runtime == null; i++) {
			Thread.sleep(10);
			runtime = context.getServiceReference(JakartarsServiceRuntime.class);
		}
		endpoint = ((String[]) runtime.getProperty("osgi.jakartars.endpoint"))[0] + "codec/";
		for (int i = 0; i < 1000 && get("one", XMI).statusCode() != 200; i++) {
			Thread.sleep(10);
		}
	}

	@AfterEach
	void stop() {
		resource.unregister();
		providerRegistration.unregister();
		http.close();
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
		return http.send(request.build(), BodyHandlers.ofString());
	}

	private HttpResponse<String> get(String path, String accept) throws IOException, InterruptedException {
		return send(HttpRequest.newBuilder(URI.create(endpoint + path)).header("Accept", accept));
	}

	private HttpResponse<String> post(String type, String body) throws IOException, InterruptedException {
		return send(HttpRequest.newBuilder(URI.create(endpoint + "name")).header("Content-Type", type)
				.POST(BodyPublishers.ofString(body)));
	}

	@Test
	void objectsAreWrittenAndRead() throws Exception {
		for (String type : List.of(XMI, JSON)) {
			HttpResponse<String> response = get("one", type);
			assertEquals(200, response.statusCode(), response.body());
			assertTrue(response.body().contains("first"), response.body());
			HttpResponse<String> name = post(type, response.body());
			assertEquals("first", name.body(), type);
		}
	}

	@Test
	void listsAreWritten() throws Exception {
		HttpResponse<String> response = get("list", XMI);
		assertEquals(200, response.statusCode(), response.body());
		assertTrue(response.body().contains("name=\"first\"") && response.body().contains("name=\"second\""), response.body());
		assertEquals(200, get("empty", XMI).statusCode());
	}

	@Test
	void invalidDocumentIsExplained() throws Exception {
		HttpResponse<String> response = post(XMI, "<ecore:EPackage");
		assertEquals(400, response.statusCode(), response.body());
		assertTrue(response.body().contains("Invalid document"), response.body());
	}

	@Test
	void eachResourceSetIsReleasedOnce() throws Exception {
		assertEquals(500, get("fail", XMI).statusCode());
		for (int i = 0; i < 200; i++) {
			assertEquals(200, get("one", XMI).statusCode());
		}
		assertTrue(provider.created.get() > 200);
		for (int i = 0; i < 500 && provider.created.get() != provider.released.get(); i++) {
			Thread.sleep(10);
		}
		assertEquals(provider.created.get(), provider.released.get());
	}
}
