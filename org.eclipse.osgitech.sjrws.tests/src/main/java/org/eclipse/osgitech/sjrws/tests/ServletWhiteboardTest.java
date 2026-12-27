/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.tests;

import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.EXTENSION;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.RESOURCE;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.await;
import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.eclipse.osgitech.sjrws.tests.Resources.Hello;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.PrototypeServiceFactory;
import org.osgi.framework.ServiceFactory;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.servlet.context.ServletContextHelper;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;

import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.SecurityContext;

/**
 * The REST whiteboard in a servlet container which it does not own: several HTTP runtimes, servlets
 * of others, and TLS with client certificates which the container handles. Only with a servlet container.
 */
@Timeout(60)
class ServletWhiteboardTest {

	private static final String HTTP_PID = "org.apache.felix.http";
	private static final String RUNTIME = "org.osgi.service.servlet.runtime.HttpServiceRuntime";
	private static final String TARGET = "osgi.http.whiteboard.target";
	private static final String PASSWORD = "changeit";
	/** Not used by anything else on this machine. */
	private static final int PORT = 22810;
	private static final int SECURE_PORT = 22811;

	/** What the application learns about its client from the container. */
	@Path("who")
	public static class Who {

		@GET
		public String get(@Context HttpServletRequest request, @Context SecurityContext security) {
			X509Certificate[] chain = (X509Certificate[]) request.getAttribute("jakarta.servlet.request.X509Certificate");
			return (chain == null ? "nobody" : chain[0].getSubjectX500Principal().getName()) + "|" + security.isSecure();
		}
	}

	/** One instance for each application, whose field stands for the request of the caller. */
	public static class Caller implements ContainerRequestFilter {

		@Context
		HttpServletRequest servletRequest;

		@Override
		public void filter(ContainerRequestContext request) {
			String before = servletRequest.getHeader("X-Id");
			// other requests pass here in the meantime
			Thread.yield();
			request.setProperty("caller", before + "/" + servletRequest.getHeader("X-Id") + "/" + servletRequest.getQueryString() + "/"
					+ (servletRequest.getAttribute("jakarta.servlet.request.X509Certificate") == null ? "no certificate" : "certificate"));
		}
	}

	/** One instance for all requests. */
	public static class Matched implements ContainerRequestFilter {

		@Context
		ResourceInfo resource;

		@Override
		public void filter(ContainerRequestContext request) {
			String before = resource.getResourceMethod().getName();
			Thread.yield();
			request.setProperty("matched", before + "/" + resource.getResourceMethod().getName());
		}
	}

	/** Tells what the filters have seen. */
	@Path("seen")
	public static class Seen {

		@GET
		@Path("one")
		public String one(@Context ContainerRequestContext request) {
			return request.getProperty("caller") + " " + request.getProperty("matched");
		}

		@GET
		@Path("two")
		public String two(@Context ContainerRequestContext request) {
			return request.getProperty("caller") + " " + request.getProperty("matched");
		}
	}

	/** A servlet of somebody else which takes every path. */
	public static class Portal extends HttpServlet {

		private static final long serialVersionUID = 1L;

		@Override
		protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
			response.setContentType("text/plain");
			response.getWriter().print("portal " + request.getRequestURI());
		}
	}

	/** Collects what the whiteboard logs. */
	private static final class Log extends Handler implements AutoCloseable {

		private final Logger logger = Logger.getLogger("org.eclipse.osgitech.sjrws.whiteboard.Whiteboard");
		private final List<String> warnings = new CopyOnWriteArrayList<>();
		private final SimpleFormatter formatter = new SimpleFormatter();

		Log() {
			logger.addHandler(this);
		}

		@Override
		public void publish(LogRecord record) {
			if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
				warnings.add(formatter.formatMessage(record));
			}
		}

		long warnings(String part) {
			return warnings.stream().filter(w -> w.contains(part)).count();
		}

		@Override
		public void flush() {
			// nothing is buffered
		}

		@Override
		public void close() {
			logger.removeHandler(this);
		}
	}

	@InjectBundleContext
	BundleContext context;

	@InjectService
	ConfigurationAdmin configurations;

	@TempDir
	File folder;

	private WhiteboardFixture whiteboard;
	private final List<Configuration> containers = new ArrayList<>();

	@BeforeEach
	void open() throws InterruptedException {
		assumeTrue(List.of(context.getBundles()).stream().anyMatch(b -> b.getSymbolicName().endsWith("sjrws.server.servlet")),
				"needs a servlet container");
		whiteboard = new WhiteboardFixture(context);
	}

	@AfterEach
	void close() throws Exception {
		if (whiteboard == null) {
			return;
		}
		for (Configuration container : containers) {
			container.delete();
		}
		// the next test needs the server, without the containers and services of this one
		await(() -> runtimes("(id=*)") == 0);
		whiteboard.close();
		configureInVain();
		whiteboard = new WhiteboardFixture(context);
		configure();
		whiteboard.close();
	}

	/** Waits until the server runs with the configuration. */
	private void configure(Object... properties) throws IOException {
		whiteboard.configure(configurations, with(Map.of(), properties));
	}

	/** For a configuration with which the whiteboard does not start. */
	private void configureInVain(Object... properties) throws IOException {
		WhiteboardFixture.update(configurations, with(Map.of(), properties));
	}

	private List<String> endpoints() {
		ServiceReference<?> reference = whiteboard.reference();
		return reference != null && reference.getProperty("osgi.jakartars.endpoint") instanceof String[] all ? List.of(all) : List.of();
	}

	/** Something which looks like a servlet container to those who only read its properties. */
	private ServiceRegistration<?> runtime(String id, String... addresses) {
		// a factory, because the framework would check that an object has the type
		return whiteboard.register(RUNTIME, new ServiceFactory<Object>() {

			@Override
			public Object getService(Bundle bundle, ServiceRegistration<Object> registration) {
				return null;
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Object> registration, Object service) {
				// nobody gets it
			}
		}, runtimeProperties(id, addresses));
	}

	private static Map<String, Object> runtimeProperties(String id, String... addresses) {
		return Map.of("id", id, "osgi.http.endpoint", addresses);
	}

	/** Starts another server of Apache Felix HTTP, as the applications do. */
	private String container(String id, Object... properties) throws Exception {
		Configuration configuration = configurations.getFactoryConfiguration(HTTP_PID, id, "?");
		containers.add(configuration);
		configuration.update(new Hashtable<>(with(Map.of("org.apache.felix.http.host", "127.0.0.1",
				"org.apache.felix.http.runtime.init.id", id), properties)));
		await(() -> runtimes("(&(id=" + id + ")(osgi.http.endpoint=*))") == 1);
		return "(id=" + id + ")";
	}

	/** The number of HTTP runtimes with these properties. */
	private int runtimes(String filter) {
		try {
			return context.getAllServiceReferences(RUNTIME, filter) instanceof Object[] all ? all.length : 0;
		} catch (InvalidSyntaxException e) {
			throw new AssertionError(e);
		}
	}

	private static String body(HttpClient client, String address) throws Exception {
		HttpResponse<String> response = client
				.send(HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(10)).build(), BodyHandlers.ofString());
		return response.statusCode() + " " + response.body();
	}

	private String body(String address) throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			return body(client, address);
		}
	}

	/**
	 * The servlets only exist in the HTTP runtimes which the target selects. So only their addresses
	 * are those of the whiteboard, whichever runtime is the first or has the highest ranking.
	 */
	@Test
	void endpointsAreThoseOfTheSelectedRuntimes() throws Exception {
		List<String> real = endpoints();
		ServiceRegistration<?> fake = runtime("fake", "http://127.0.0.1:9/");
		configure(TARGET, "(id=fake)");
		await(() -> endpoints().equals(List.of("http://127.0.0.1:9/")));

		// the container changes its addresses
		fake.setProperties(new Hashtable<>(runtimeProperties("fake", "http://127.0.0.1:10/", "http://localhost:10/")));
		await(() -> endpoints().equals(List.of("http://localhost:10/", "http://127.0.0.1:10/")));

		// a second runtime is selected as well
		ServiceRegistration<?> second = runtime("fake", "http://127.0.0.1:11/");
		await(() -> endpoints().size() == 3 && endpoints().contains("http://127.0.0.1:11/"));
		second.unregister();
		await(() -> endpoints().equals(List.of("http://localhost:10/", "http://127.0.0.1:10/")));

		// without a target the servlets are in all of them
		configure();
		await(() -> endpoints().containsAll(real) && endpoints().contains("http://127.0.0.1:10/"));
		fake.unregister();
		await(() -> endpoints().equals(real));
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		assertEquals("a", whiteboard.get("hello").body());
	}

	/** A change of the target is a change of the server, although no property of this implementation changes. */
	@Test
	void targetIsAppliedAtRuntime() throws Exception {
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		String first = whiteboard.endpoint();
		String target = container("second", "org.osgi.service.http.port", PORT);
		configure(TARGET, target);
		await(() -> endpoints().equals(List.of("http://127.0.0.1:" + PORT + "/")));
		assertEquals("200 a", body("http://127.0.0.1:" + PORT + "/hello"));
		assertTrue(body(first + "hello").startsWith("404"), "the servlet is still in the other container");

		configure(TARGET, "(!" + target + ")");
		await(() -> endpoints().contains(first) && !endpoints().contains("http://127.0.0.1:" + PORT + "/"));
		assertEquals("200 a", body(first + "hello"));
		assertTrue(body("http://127.0.0.1:" + PORT + "/hello").startsWith("404"), "the servlet is still in the other container");
	}

	/** Often the configuration is there before the container it names. */
	@Test
	void runtimeWhichAppearsLaterIsUsed() throws Exception {
		try (Log log = new Log()) {
			configureInVain(TARGET, "(id=later)");
			await(() -> whiteboard.runtime() == null);
			// other containers are of no interest
			runtime("other", "http://127.0.0.1:9/").unregister();
			ServiceRegistration<?> later = runtime("later", "http://127.0.0.1:10/");
			await(() -> endpoints().equals(List.of("http://127.0.0.1:10/")));
			assertEquals(1, log.warnings(TARGET), log.warnings::toString);
			assertEquals(1, log.warnings.size(), log.warnings::toString);
			later.unregister();
			await(() -> whiteboard.runtime() == null);
		}
	}

	/**
	 * Without a network interface besides loopback the container publishes no address, but it listens:
	 * the applications must be served, and the address is added when there is one.
	 */
	@Test
	void runtimeWithoutAnAddressIsUsed() throws Exception {
		try (Log log = new Log()) {
			ServiceRegistration<?> silent = runtime("silent");
			configure(TARGET, "(id=silent)");
			assertEquals(List.of(), endpoints());
			silent.setProperties(new Hashtable<>(runtimeProperties("silent", "http://127.0.0.1:10/")));
			await(() -> endpoints().equals(List.of("http://127.0.0.1:10/")));
			assertEquals(List.of(), log.warnings, log.warnings::toString);
			silent.unregister();
			await(() -> whiteboard.runtime() == null);
		}
	}

	/**
	 * Only the container knows the whole path in front of the applications: the path of a context of
	 * others is in no published address, and without a network there is no address at all. So the
	 * servlets tell it, and the applications and the published addresses follow.
	 */
	@Test
	void pathOfTheContainerIsTheOneItTells() throws Exception {
		String base = whiteboard.endpoint();
		whiteboard.register(ServletContextHelper.class, new ServletContextHelper() {
			// the default allows all requests
		}, Map.of("osgi.http.whiteboard.context.name", "api", "osgi.http.whiteboard.context.path", "/api"));
		configure("osgi.http.whiteboard.context.select", "(osgi.http.whiteboard.context.name=api)");
		whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
		whiteboard.add(Application.class, new Resources.EmptyApplication(),
				with(Map.of(), "osgi.jakartars.application.base", "/app", "osgi.jakartars.name", "app"));
		whiteboard.add(Hello.class, new Hello("b"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=app)"));
		await(() -> endpoints().contains(base + "api/") && status(base + "api/app/hello") == 200);
		assertEquals("200 a", body(base + "api/hello"));
		assertEquals("200 b", body(base + "api/app/hello"));
	}

	private int status(String address) {
		try {
			return Integer.parseInt(body(address).substring(0, 3));
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	/** Nobody may believe that these settings protect anything: here only the container can do that. */
	@Test
	void tlsSettingsAreRejectedWithAMessage() throws Exception {
		File store = keyStore("server");
		try (Log log = new Log()) {
			configureInVain("sjrws.tls.keystore", store.toString(), "sjrws.tls.keystore.password", PASSWORD, "sjrws.tls.client.auth",
					"mandatory", "sjrws.tls.truststore", trust(store).toString(), "sjrws.tls.truststore.password", PASSWORD);
			await(() -> whiteboard.runtime() == null && log.warnings("sjrws.tls.keystore") > 0);
			assertEquals(1, log.warnings("servlet container decides"), log.warnings::toString);
			assertEquals(1, log.warnings.size(), log.warnings::toString);
		}
		configure();
		assertEquals(404, whiteboard.status("hello"));
	}

	/**
	 * The container verifies the certificate of the client, and the application reads it from the
	 * request of the container.
	 */
	@Test
	void clientCertificateOfTheContainerReachesTheApplication() throws Exception {
		File server = keyStore("server");
		File user = keyStore("user");
		String target = container("secure", "org.apache.felix.http.enable", false, "org.apache.felix.https.enable", true,
				"org.osgi.service.http.port.secure", SECURE_PORT, "org.apache.felix.https.keystore", server.toString(),
				"org.apache.felix.https.keystore.password", PASSWORD, "org.apache.felix.https.keystore.key.password", PASSWORD,
				"org.apache.felix.https.truststore", trust(user).toString(), "org.apache.felix.https.truststore.password", PASSWORD,
				"org.apache.felix.https.truststore.type", "PKCS12", "org.apache.felix.https.keystore.type", "PKCS12",
				"org.apache.felix.https.clientcertificate", "needs");
		configure(TARGET, target);
		String address = "https://127.0.0.1:" + SECURE_PORT + "/";
		await(() -> endpoints().equals(List.of(address)));
		whiteboard.add(Who.class, new Who(), RESOURCE);
		try (HttpClient known = HttpClient.newBuilder().sslContext(tls(server, user)).build()) {
			assertEquals("200 CN=user|true", body(known, address + "who"));
		}
	}

	/**
	 * A portal has a servlet for every path in the same container. The REST whiteboard only takes the
	 * paths below its own one, whoever was registered first.
	 */
	@Test
	void servletsOfOthersKeepTheirPaths() throws Exception {
		String base = whiteboard.endpoint();
		List<String> all = endpoints();
		for (boolean portalFirst : List.of(true, false)) {
			String name = portalFirst ? "portal first" : "REST first";
			ServiceRegistration<?> portal = portalFirst ? portal() : null;
			configure("sjrws.context.path", "/rest");
			assertEquals(all.stream().map(e -> e + "rest/").toList(), endpoints(), name);
			if (!portalFirst) {
				portal = portal();
			}
			whiteboard.add(Hello.class, new Hello("a"), RESOURCE);
			whiteboard.add(Application.class, new Resources.EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/app", "osgi.jakartars.name", "app"));
			whiteboard.add(Hello.class, new Hello("b"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=app)"));
			await(() -> whiteboard.status("app/hello") == 200 && portalAnswers(base));
			assertEquals("200 a", body(base + "rest/hello"), name);
			assertEquals("200 b", body(base + "rest/app/hello"), name);
			assertEquals(404, whiteboard.status("nothing"), name);
			assertEquals("200 portal /index.html", body(base + "index.html"), name);
			assertEquals("200 portal /hello", body(base + "hello"), name);
			assertEquals("200 portal /", body(base), name);
			assertEquals("200 portal /restaurant", body(base + "restaurant"), name);
			portal.unregister();
			whiteboard.close();
			whiteboard = new WhiteboardFixture(context);
			configure();
			assertEquals(all, endpoints(), name);
		}
	}

	/**
	 * Without a path of its own the REST whiteboard only answers at the root what nobody else wants: a servlet
	 * of others on all paths wins, whoever was registered first. Applications with a base path keep it.
	 */
	@Test
	void servletOfOthersWinsAtTheRoot() throws Exception {
		String base = whiteboard.endpoint();
		for (boolean portalFirst : List.of(true, false)) {
			String name = portalFirst ? "portal first" : "REST first";
			ServiceRegistration<?> portal = portalFirst ? portal() : null;
			// registers the servlets of the REST whiteboard again, so that they are the younger ones
			configure("sjrws.context.path", "/other");
			configure();
			if (!portalFirst) {
				portal = portal();
			}
			whiteboard.add(Application.class, new Resources.EmptyApplication(),
					with(Map.of(), "osgi.jakartars.application.base", "/app", "osgi.jakartars.name", "app"));
			whiteboard.add(Hello.class, new Hello("b"), with(RESOURCE, "osgi.jakartars.application.select", "(osgi.jakartars.name=app)"));
			await(() -> whiteboard.status("app/hello") == 200 && portalAnswers(base));
			assertEquals("200 b", body(base + "app/hello"), name);
			assertEquals("200 portal /api/app/service/op", body(base + "api/app/service/op"), name);
			assertEquals("200 portal /", body(base), name);
			portal.unregister();
			whiteboard.close();
			whiteboard = new WhiteboardFixture(context);
		}
	}

	private boolean portalAnswers(String base) {
		try {
			return body(base + "index.html").startsWith("200 portal");
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	/** Without waiting for it: as long as the REST whiteboard has no path of its own, it takes every path. */
	private ServiceRegistration<?> portal() {
		return whiteboard.register(Servlet.class, new Portal(),
				Map.of("osgi.http.whiteboard.servlet.pattern", "/*", "osgi.http.whiteboard.servlet.name", "portal"));
	}

	/**
	 * Fields with {@code @Context} are set once, but many requests use the object at the same time.
	 * Each of them has to see its own request and its own resource method.
	 */
	@Test
	void contextFieldsBelongToTheRequestOfTheCaller() throws Exception {
		whiteboard.add(Seen.class, new Seen(), RESOURCE);
		whiteboard.add(ContainerRequestFilter.class, new Matched(), with(EXTENSION, "osgi.jakartars.name", "matched"));
		long before = whiteboard.changeCount();
		whiteboard.register(ContainerRequestFilter.class, new PrototypeServiceFactory<Caller>() {

			@Override
			public Caller getService(Bundle bundle, ServiceRegistration<Caller> registration) {
				return new Caller();
			}

			@Override
			public void ungetService(Bundle bundle, ServiceRegistration<Caller> registration, Caller service) {
				// nothing to release
			}
		}, with(EXTENSION, "osgi.jakartars.name", "caller"));
		await(() -> whiteboard.changeCount() > before);
		String base = whiteboard.endpoint();
		int clients = 16;
		int requests = 100;
		List<String> wrong = new CopyOnWriteArrayList<>();
		try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
				ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int c = 0; c < clients; c++) {
				int number = c;
				threads.submit(() -> {
					for (int i = 0; i < requests; i++) {
						String id = number + "-" + i;
						String method = (number + i) % 2 == 0 ? "one" : "two";
						String expected = "200 " + id + "/" + id + "/q=" + id + "/no certificate " + method + "/" + method;
						try {
							HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + "seen/" + method + "?q=" + id))
									.header("X-Id", id).timeout(Duration.ofSeconds(20)).build(), BodyHandlers.ofString());
							String actual = response.statusCode() + " " + response.body();
							if (!expected.equals(actual)) {
								wrong.add(expected + " but was " + actual);
							}
						} catch (IOException | InterruptedException | RuntimeException e) {
							wrong.add(expected + " but failed with " + e);
						}
					}
				});
			}
		}
		assertEquals(List.of(), wrong.stream().limit(5).toList(), () -> wrong.size() + " of " + clients * requests + " requests");
	}

	private File keyStore(String name) throws Exception {
		File file = new File(folder, name + ".p12");
		Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/keytool").getPath(), "-genkeypair",
				"-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=" + name, "-ext", "SAN=ip:127.0.0.1",
				"-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", PASSWORD).redirectErrorStream(true).start();
		process.getInputStream().readAllBytes();
		assertEquals(0, process.waitFor());
		return file;
	}

	private static KeyStore load(File file) throws Exception {
		KeyStore store = KeyStore.getInstance("PKCS12");
		try (InputStream in = new FileInputStream(file)) {
			store.load(in, PASSWORD.toCharArray());
		}
		return store;
	}

	/** A store with the certificate, but without the key. */
	private File trust(File file) throws Exception {
		KeyStore source = load(file);
		KeyStore result = KeyStore.getInstance("PKCS12");
		result.load(null, null);
		String alias = source.aliases().nextElement();
		result.setCertificateEntry(alias, source.getCertificate(alias));
		File trusted = new File(folder, "trust-" + file.getName());
		try (OutputStream out = new FileOutputStream(trusted)) {
			result.store(out, PASSWORD.toCharArray());
		}
		return trusted;
	}

	/** Trusts the server and shows the certificate of the user. */
	private SSLContext tls(File server, File user) throws Exception {
		KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		keys.init(load(user), PASSWORD.toCharArray());
		TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		trust.init(load(trust(server)));
		SSLContext result = SSLContext.getInstance("TLS");
		result.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
		return result;
	}
}
