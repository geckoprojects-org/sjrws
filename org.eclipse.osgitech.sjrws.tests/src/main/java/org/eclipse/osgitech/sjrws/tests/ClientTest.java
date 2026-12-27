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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Hashtable;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.client.runtime.ClientFailure;
import org.eclipse.osgitech.sjrws.client.runtime.ClientRuntimeDTO;
import org.eclipse.osgitech.sjrws.client.runtime.FailedClientDTO;
import org.eclipse.osgitech.sjrws.client.runtime.JakartarsClientRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

/** Named clients and the extensions which are bound to them. */
@Timeout(20)
class ClientTest {

	private static final String PID = "org.eclipse.osgitech.sjrws.client";
	private static final String CLIENT_SELECT = "osgi.jakartars.client.select";

	/** A type nobody knows without the extension. */
	public record Point(int x, int y) {
	}

	/** Reads and writes points. */
	public static class PointCodec implements MessageBodyReader<Point>, MessageBodyWriter<Point> {

		@Override
		public boolean isReadable(Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType) {
			return type == Point.class;
		}

		@Override
		public Point readFrom(Class<Point> type, Type genericType, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, String> headers, InputStream in) throws IOException {
			String[] parts = new String(in.readAllBytes(), StandardCharsets.UTF_8).split(",");
			return new Point(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
		}

		@Override
		public boolean isWriteable(Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType) {
			return type == Point.class;
		}

		@Override
		public void writeTo(Point point, Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
			out.write((point.x() + "," + point.y()).getBytes(StandardCharsets.UTF_8));
		}
	}

	@Path("mirror")
	public static class Mirror {

		@POST
		@Consumes("application/x-point")
		public Point mirror(Point point) {
			return new Point(point.y(), point.x());
		}
	}

	/** Answers without a server. */
	public static class Abort implements ClientRequestFilter {

		private final String text;

		public Abort(String text) {
			this.text = text;
		}

		@Override
		public void filter(ClientRequestContext context) {
			context.abortWith(Response.ok(text).build());
		}
	}

	@InjectBundleContext
	BundleContext context;

	@InjectService
	ConfigurationAdmin configurations;

	private WhiteboardFixture whiteboard;

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
	}

	@AfterEach
	void close() throws Exception {
		whiteboard.close();
		Configuration[] all = configurations.listConfigurations("(service.factoryPid=" + PID + ")");
		if (all != null) {
			for (Configuration configuration : all) {
				configuration.delete();
			}
		}
		await(() -> references(Client.class, "x") == null);
	}

	private <T> ServiceReference<T> references(Class<T> type, String name) {
		try {
			Collection<ServiceReference<T>> found = context.getServiceReferences(type, "(osgi.jakartars.client.name=" + name + ")");
			return found.isEmpty() ? null : found.iterator().next();
		} catch (InvalidSyntaxException e) {
			throw new AssertionError(e);
		}
	}

	private <T> T service(Class<T> type, String name) {
		await(() -> references(type, name) != null);
		return context.getService(references(type, name));
	}

	private void configure(String name, Object... properties) throws IOException {
		configurations.getFactoryConfiguration(PID, name, "?").update(new Hashtable<>(with(Map.of(), properties)));
	}

	private static String call(WebTarget target) {
		return target.request().get(String.class);
	}

	@Test
	void defaultClientExists() {
		whiteboard.add(Resources.Hello.class, new Resources.Hello("a"), RESOURCE);
		assertEquals("a", call(service(Client.class, ".default").target(whiteboard.endpoint()).path("hello")));
		Client own = context.getServiceObjects(references(ClientBuilder.class, ".default")).getService().build();
		assertEquals("a", call(own.target(whiteboard.endpoint()).path("hello")));
		own.close();
	}

	@Test
	void extensionIsAddedToTheSelectedClientOnly() throws Exception {
		configure("x");
		configure("y");
		Client x = service(Client.class, "x");
		Client y = service(Client.class, "y");
		whiteboard.register(ClientRequestFilter.class, new Abort("filtered"),
				Map.of(CLIENT_SELECT, new String[] { "(osgi.jakartars.client.name=other)", "(osgi.jakartars.client.name=x)" }));
		WebTarget target = x.target("http://localhost:1/");
		await(() -> {
			try {
				return call(target).equals("filtered");
			} catch (ProcessingException e) {
				return false;
			}
		});
		assertThrows(ProcessingException.class, () -> call(y.target("http://localhost:1/")));
	}

	@Test
	void sameExtensionServesApplicationAndClient() throws Exception {
		configure("x");
		Client client = service(Client.class, "x");
		whiteboard.add(Mirror.class, new Mirror(), RESOURCE);
		ServiceRegistration<?> codec = context.registerService(
				new String[] { MessageBodyReader.class.getName(), MessageBodyWriter.class.getName() }, new PointCodec(),
				new Hashtable<>(with(EXTENSION, CLIENT_SELECT, "(osgi.jakartars.client.name=x)")));
		try {
			WebTarget target = client.target(whiteboard.endpoint()).path("mirror");
			await(() -> {
				try {
					return target.request().post(Entity.entity(new Point(1, 2), "application/x-point"), Point.class)
							.equals(new Point(2, 1));
				} catch (ProcessingException | WebApplicationException e) {
					return false;
				}
			});
		} finally {
			codec.unregister();
		}
		assertThrows(ProcessingException.class, () -> client.target(whiteboard.endpoint()).path("mirror").request()
				.post(Entity.entity(new Point(1, 2), "application/x-point")));
	}

	/** The extension does not know anything about clients, like the existing ones for EMF. */
	@Test
	void clientAsksForExtensions() throws Exception {
		configure("x", "extension.filters", "(osgi.jakartars.name=codec)");
		Thread.sleep(200);
		assertNull(references(Client.class, "x"), "must wait for the extension");
		ServiceRegistration<ClientRequestFilter> extension = whiteboard.register(ClientRequestFilter.class, new Abort("1"),
				with(EXTENSION, "osgi.jakartars.name", "codec"));
		Client client = service(Client.class, "x");
		assertEquals("1", call(client.target("http://localhost:1/")));
		Client built = service(ClientBuilder.class, "x").build();
		assertEquals("1", call(built.target("http://localhost:1/")));

		extension.unregister();
		assertNull(references(Client.class, "x"));
		assertNull(references(ClientBuilder.class, "x"));
		assertThrows(IllegalStateException.class, () -> call(built.target("http://localhost:1/")));

		whiteboard.register(ClientRequestFilter.class, new Abort("2"), with(EXTENSION, "osgi.jakartars.name", "codec"));
		assertNotNull(service(Client.class, "x"));
		assertEquals("2", call(built.target("http://localhost:1/")));
		built.close();
	}

	@Test
	void unregisterWaitsForTheRequest() throws Exception {
		configure("x");
		Client client = service(Client.class, "x");
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ServiceRegistration<ClientRequestFilter> filter = whiteboard.register(ClientRequestFilter.class, c -> {
			entered.countDown();
			try {
				release.await(15, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			c.abortWith(Response.ok("done").build());
		}, with(Map.of(), CLIENT_SELECT, "(osgi.jakartars.client.name=x)", "osgi.jakartars.name", "waiting"));
		await(() -> filter.getReference().getUsingBundles() != null);
		CompletableFuture<String> response = CompletableFuture.supplyAsync(() -> call(client.target("http://localhost:1/")));
		entered.await();
		CompletableFuture<Void> unregister = CompletableFuture.runAsync(filter::unregister);
		Thread.sleep(200);
		assertFalse(unregister.isDone());
		release.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS));
		unregister.get(2, TimeUnit.SECONDS);
	}

	@Test
	void settingsAreNotPublished() throws Exception {
		configure("x", "sjrws.client.tls.truststore.password", "secret", "stage", "test");
		await(() -> references(Client.class, "x") != null);
		ServiceReference<Client> reference = references(Client.class, "x");
		assertEquals("test", reference.getProperty("stage"));
		for (String key : reference.getPropertyKeys()) {
			assertFalse(key.startsWith("sjrws."), key);
		}
		assertTrue(context.getService(reference).getConfiguration().getProperties().isEmpty());
	}

	@Test
	void closingTheSharedClientDoesNotAffectTheBuilder() throws Exception {
		configure("x");
		Client shared = service(Client.class, "x");
		shared.close();
		assertThrows(IllegalStateException.class, () -> shared.target("http://localhost:1/"));
		assertNotNull(service(ClientBuilder.class, "x").build().target("http://localhost:1/"));
	}

	private ClientRuntimeDTO state() {
		return context.getService(context.getServiceReference(JakartarsClientRuntime.class)).getRuntimeDTO();
	}

	private FailedClientDTO failed(String name) {
		return Stream.of(state().failedClientDTOs).filter(c -> c.name.equals(name)).findFirst().orElse(null);
	}

	@Test
	void factoryPidIsAnnounced() {
		service(ClientBuilder.class, ".default");
		assertEquals(PID, references(ClientBuilder.class, ".default").getProperty("osgi.jakartars.client.factorypid"));
	}

	@Test
	void nameCanBeConfigured() throws Exception {
		configure("x", "name", "broker");
		assertNotNull(service(Client.class, "broker"));
		assertEquals("broker", Stream.of(state().clientDTOs).map(c -> c.name).filter("broker"::equals).findFirst().orElse(null));
		configure("y", "name", "broker");
		await(() -> failed("broker") != null);
		assertEquals(ClientFailure.DUPLICATE_NAME, failed("broker").failureReason);
		assertEquals(PID + "~y", failed("broker").pid);
	}

	@Test
	void missingExtensionsAreReported() throws Exception {
		configure("x", "extension.filters", new String[] { "(osgi.jakartars.name=a)", "(osgi.jakartars.name=b)" });
		whiteboard.register(ClientRequestFilter.class, new Abort("1"), with(EXTENSION, "osgi.jakartars.name", "a"));
		await(() -> failed("x") != null && failed("x").unsatisfiedFilters.length == 1);
		assertEquals("(osgi.jakartars.name=b)", failed("x").unsatisfiedFilters[0]);
		assertTrue(failed("x").message.contains("(osgi.jakartars.name=b)"), failed("x").message);
		ServiceRegistration<Feature> broken = whiteboard.register(Feature.class, f -> {
			throw new IllegalStateException("on purpose");
		}, with(EXTENSION, "osgi.jakartars.name", "b"));
		await(() -> failed("x").message.contains("on purpose"));
		broken.unregister();
		whiteboard.register(ClientRequestFilter.class, new Abort("2"), with(EXTENSION, "osgi.jakartars.name", "b"));
		assertNotNull(service(Client.class, "x"));
		// the client is registered first, its state follows
		await(() -> failed("x") == null);
	}

	@Test
	void missingTransportIsReported() throws Exception {
		configure("x", "sjrws.client.transport", "other");
		await(() -> failed("x") != null);
		assertEquals(ClientFailure.TRANSPORT_UNAVAILABLE, failed("x").failureReason);
		assertTrue(failed("x").message.contains("\"other\"") && failed("x").message.contains("Available: "), failed("x").message);
		assertNull(references(Client.class, "x"));
	}

	@Test
	void invalidSettingsAreReported() throws Exception {
		configure("x", "extension.filters", "(broken");
		configure("y", "sjrws.client.read.timeout", "soon");
		await(() -> failed("x") != null && failed("y") != null);
		assertTrue(failed("x").message.contains("(broken"), failed("x").message);
		assertTrue(failed("y").message.contains("read.timeout"), failed("y").message);
	}

	@Test
	void unusedExtensionsAreReported() {
		whiteboard.register(ClientRequestFilter.class, new Abort("1"), Map.of(CLIENT_SELECT, "(osgi.jakartars.client.name=nobody)"));
		await(() -> state().failedExtensionDTOs.length == 1);
		assertEquals(ClientFailure.REQUIRED_CLIENT_UNAVAILABLE, state().failedExtensionDTOs[0].failureReason);
		assertTrue(state().failedExtensionDTOs[0].message.contains("nobody"));
	}
}
