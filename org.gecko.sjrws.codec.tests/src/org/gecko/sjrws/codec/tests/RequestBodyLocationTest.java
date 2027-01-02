/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.codec.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.fennec.codec.rest.annotations.ValidateContent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.service.url.AbstractURLStreamHandlerService;
import org.osgi.service.url.URLConstants;
import org.osgi.service.url.URLStreamHandlerService;
import org.osgi.test.common.annotation.InjectBundleContext;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;

/**
 * A request body is data: reading it opens no location the body names and loads no class the body names.
 * The resource set is the one of the default provider, as in a running system.
 */
@Timeout(30)
class RequestBodyLocationTest {

	private static final String XMI = "application/xmi";
	private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
	private static final String ECORE_NAMESPACES = "xmi:version=\"2.0\" xmlns:xmi=\"http://www.omg.org/XMI\" "
			+ "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
			+ "xmlns:ecore=\"http://www.eclipse.org/emf/2002/Ecore\"";

	@Path("bodies")
	public static class BodyResource {

		@GET
		@Path("ready")
		@Produces("text/plain")
		public String ready() {
			return "ready, context class loader: " + Thread.currentThread().getContextClassLoader();
		}

		@POST
		@Path("object")
		@Consumes(XMI)
		@Produces("text/plain")
		public String object(EObject object) {
			return object.eClass().getName() + " of " + object.eClass().getEPackage().getNsURI();
		}

		@POST
		@Path("validated")
		@Consumes(XMI)
		@Produces("text/plain")
		public String validated(@ValidateContent EPackage ePackage) {
			return superTypes(ePackage);
		}

		@POST
		@Path("navigated")
		@Consumes(XMI)
		@Produces("text/plain")
		public String navigated(EPackage ePackage) {
			return superTypes(ePackage);
		}

		@POST
		@Path("resource")
		@Consumes(XMI)
		@Produces("text/plain")
		public String resource(Resource resource) {
			return superTypes((EPackage) resource.getContents().get(0));
		}

		/** What an application does with a model: it follows the references. */
		private static String superTypes(EPackage ePackage) {
			return ePackage.getEClassifiers().stream().filter(EClass.class::isInstance).map(EClass.class::cast)
					.flatMap(c -> c.getESuperTypes().stream()).map(c -> c.eIsProxy() ? "proxy" : "resolved " + c.getName())
					.collect(Collectors.joining(",", "super types: ", ""));
		}
	}

	@InjectBundleContext
	BundleContext context;

	private final HttpClient http = HttpClient.newHttpClient();
	@TempDir
	File directory;

	private LocalProbe probe;
	private ServiceRegistration<?> resource;
	private String endpoint;

	@BeforeEach
	void start() throws Exception {
		probe = new LocalProbe();
		resource = context.registerService(BodyResource.class, new BodyResource(),
				new Hashtable<>(Map.of("osgi.jakartars.resource", true)));
		ServiceReference<JakartarsServiceRuntime> runtime = null;
		for (int i = 0; i < 1000 && runtime == null; i++) {
			Thread.sleep(10);
			runtime = context.getServiceReference(JakartarsServiceRuntime.class);
		}
		endpoint = ((String[]) runtime.getProperty("osgi.jakartars.endpoint"))[0] + "bodies/";
		for (int i = 0; i < 1000 && ready().statusCode() != 200; i++) {
			Thread.sleep(10);
		}
		// the readers are bound: a valid body is read
		for (int i = 0; i < 1000 && post("navigated", packageWithSuperType("")).statusCode() != 200; i++) {
			Thread.sleep(10);
		}
	}

	@AfterEach
	void stop() throws Exception {
		resource.unregister();
		http.close();
		probe.close();
	}

	private HttpResponse<String> ready() throws IOException, InterruptedException {
		return http.send(HttpRequest.newBuilder(URI.create(endpoint + "ready")).build(), BodyHandlers.ofString());
	}

	private HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
		return http.send(HttpRequest.newBuilder(URI.create(endpoint + path)).header("Content-Type", XMI)
				.POST(BodyPublishers.ofString(body)).build(), BodyHandlers.ofString());
	}

	private static String packageWithSuperType(String superType) {
		return HEAD + "<ecore:EPackage " + ECORE_NAMESPACES + " name=\"p\" nsURI=\"http://example.org/p\" nsPrefix=\"p\">"
				+ "<eClassifiers xsi:type=\"ecore:EClass\" name=\"A\"" + superType + "/></ecore:EPackage>";
	}

	private static String describe(HttpResponse<String> response) {
		return response.statusCode() + " " + response.body();
	}

	/**
	 * Spellings of a location on the probe. The resource set of Fennec refuses plain http(s) to a host
	 * which is not on its allow-list; the others do not pass that check.
	 */
	static Stream<String> locations() {
		return Stream.of("http://%s/evil.ecore", "jar:http://%s/evil.jar!/evil.ecore", "ftp://%s/evil.ecore");
	}

	private String location(String form) {
		return form.formatted("127.0.0.1:" + probe.port());
	}

	private String modelFile(String className) throws IOException {
		File file = File.createTempFile("model", ".ecore", directory);
		Files.writeString(file.toPath(), HEAD + "<ecore:EPackage " + ECORE_NAMESPACES + " name=\"fromfile\" nsURI=\"urn:from-file\" "
				+ "nsPrefix=\"f\"><eClassifiers xsi:type=\"ecore:EClass\" name=\"" + className + "\"/></ecore:EPackage>");
		return file.toURI().toString();
	}

	@ParameterizedTest
	@MethodSource("locations")
	void unknownNamespaceIsNotOpened(String form) throws Exception {
		HttpResponse<String> response = post("object", HEAD + "<x:A xmlns:x=\"" + location(form) + "\"/>");

		assertEquals(List.of(), probe.requests(), "requests the server sent to the namespace; it answered " + describe(response));
		assertEquals(400, response.statusCode(), response.body());
	}

	@ParameterizedTest
	@MethodSource("locations")
	void schemaLocationIsNotOpened(String form) throws Exception {
		HttpResponse<String> response = post("object", HEAD + "<x:A xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
				+ "xmlns:x=\"urn:unknown\" xsi:schemaLocation=\"urn:unknown " + location(form) + "\"/>");

		assertEquals(List.of(), probe.requests(),
				"requests the server sent to the schema location; it answered " + describe(response));
		assertEquals(400, response.statusCode(), response.body());
	}

	@Test
	void modelInLocalFileIsNotUsed() throws Exception {
		HttpResponse<String> response = post("object", HEAD + "<x:A xmlns:x=\"" + modelFile("A") + "\"/>");

		assertEquals(400, response.statusCode(),
				"an object of a class only a file named by the body defines reached the resource method: " + response.body());
	}

	@Test
	void answerDoesNotTellWhetherAFileExists() throws Exception {
		// names of the same length: the message carries the column where the element ends
		File existing = new File(directory, "existing.txt");
		File absent = new File(directory, "missing1.txt");
		Files.writeString(existing.toPath(), "no model");
		String missing = post("object", HEAD + "<x:A xmlns:x=\"" + absent.toURI() + "\"/>").body();
		String present = post("object", HEAD + "<x:A xmlns:x=\"" + existing.toURI() + "\"/>").body();

		assertEquals(missing.replace(absent.toURI().toString(), "FILE"), present.replace(existing.toURI().toString(), "FILE"));
	}

	@Test
	void javaNamespaceLoadsNoClassOfTheApplication() throws Exception {
		int before = ClassInitializations.COUNT.get();

		HttpResponse<String> response = post("object", HEAD + "<x:A xmlns:x=\"java://"
				+ RequestBodyLocationTest.class.getPackageName() + ".InitializationProbe\"/>");

		assertEquals(0, ClassInitializations.COUNT.get() - before,
				"initializations of the class the body named; " + ready().body() + "; answer " + describe(response));
		assertEquals(400, response.statusCode(), response.body());
	}

	/**
	 * The class loader of a request thread sees the classes of the Java runtime. Initializing
	 * {@code sun.java2d.Disposer} starts a thread of this name, which nothing else here does.
	 */
	@Test
	void javaNamespaceInitializesNoClassOfTheRuntime() throws Exception {
		assumeFalse(threadNames().contains("Java2D Disposer"), "the class is initialized already");

		HttpResponse<String> response = post("object", HEAD + "<x:A xmlns:x=\"java://sun.java2d.Disposer\"/>");

		assertFalse(threadNames().contains("Java2D Disposer"),
				"the class the body named was initialized and started its thread; " + ready().body());
		assertEquals(400, response.statusCode(), response.body());
	}

	private static Set<String> threadNames() {
		return Thread.getAllStackTraces().keySet().stream().map(Thread::getName).collect(Collectors.toSet());
	}

	@ParameterizedTest
	@MethodSource("locations")
	void validationOpensNoReference(String form) throws Exception {
		HttpResponse<String> response = post("validated", packageWithSuperType(" eSuperTypes=\"" + location(form) + "#//B\""));

		assertEquals(List.of(), probe.requests(),
				"requests the validation sent to the href of the body; the server answered " + describe(response));
	}

	@Test
	void validationResolvesNoReferenceToALocalFile() throws Exception {
		HttpResponse<String> response = post("validated", packageWithSuperType(" eSuperTypes=\"" + modelFile("B") + "#//B\""));

		assertFalse(response.body().contains("resolved B"), "the server answered " + describe(response));
	}

	@Test
	void objectReadWithoutValidationResolvesNoReference() throws Exception {
		HttpResponse<String> response = post("navigated", packageWithSuperType(" eSuperTypes=\"" + modelFile("B") + "#//B\""));

		assertEquals("200 super types: proxy", describe(response));
	}

	@ParameterizedTest
	@MethodSource("locations")
	void resourceReadFromBodyOpensNoReference(String form) throws Exception {
		HttpResponse<String> response = post("resource", packageWithSuperType(" eSuperTypes=\"" + location(form) + "#//B\""));

		assertEquals(List.of(), probe.requests(),
				"requests sent when the application followed a reference of the body; the server answered " + describe(response));
	}

	@Test
	void resourceReadFromBodyResolvesNoReferenceToALocalFile() throws Exception {
		HttpResponse<String> response = post("resource", packageWithSuperType(" eSuperTypes=\"" + modelFile("B") + "#//B\""));

		assertFalse(response.body().contains("resolved B"), "the server answered " + describe(response));
	}

	/**
	 * Opens {@code platform:/plugin} as the runtime of Eclipse does, which these tests do not install. A model in an
	 * installed bundle is not for clients: it has to be registered.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "object", "validated", "navigated", "resource" })
	void installedBundleIsNotOpened(String path) throws Exception {
		List<String> opened = new CopyOnWriteArrayList<>();
		String model = Files.readString(new File(URI.create(modelFile("B"))).toPath());
		ServiceRegistration<?> handler = context.registerService(URLStreamHandlerService.class, new AbstractURLStreamHandlerService() {
			@Override
			public URLConnection openConnection(URL url) {
				opened.add(url.toString());
				return new URLConnection(url) {
					@Override
					public void connect() {
						// the content is here already
					}

					@Override
					public InputStream getInputStream() {
						return new ByteArrayInputStream(model.getBytes(StandardCharsets.UTF_8));
					}
				};
			}
		}, new Hashtable<>(Map.of(URLConstants.URL_HANDLER_PROTOCOL, "platform")));
		try {
			String location = "platform:/plugin/org.example.bundle/model/test.ecore";
			// the setup: whoever opens the location gets the model
			assertEquals(model, new String(URI.create(location).toURL().openStream().readAllBytes(), StandardCharsets.UTF_8));
			opened.clear();

			HttpResponse<String> response = path.equals("object")
					? post(path, HEAD + "<x:B xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:x=\"urn:from-file\" "
							+ "xsi:schemaLocation=\"urn:from-file " + location + "\"/>")
					: post(path, packageWithSuperType(" eSuperTypes=\"" + location + "#//B\""));

			assertEquals(List.of(), opened, "the server answered " + describe(response));
			assertEquals(path.equals("object") || path.equals("validated") ? 400 : 200, response.statusCode(), response.body());
		} finally {
			handler.unregister();
		}
	}
}
