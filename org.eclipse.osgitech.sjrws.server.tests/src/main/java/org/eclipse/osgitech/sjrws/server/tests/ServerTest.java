/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Paths;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.GenericEntity;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;
import jakarta.ws.rs.sse.SseEventSource;

/** What every transport has to fulfil. The transport is found by the {@link java.util.ServiceLoader}. */
public class ServerTest {

	public static class Page {
		@QueryParam("size")
		@DefaultValue("10")
		public int size;
		@HeaderParam("X-Tag")
		public List<String> tags;
	}

	@Path("things")
	@Produces(MediaType.TEXT_PLAIN)
	public static class Things {

		@Context
		UriInfo uriInfo;

		@GET
		public String list(@BeanParam Page page) {
			return page.size + ":" + page.tags;
		}

		@GET
		@Path("{id}")
		public String get(@PathParam("id") int id) {
			return "thing " + id + " " + uriInfo.getMatchedResourceTemplate();
		}

		@POST
		@Consumes(MediaType.TEXT_PLAIN)
		public Response create(String name) {
			return Response.created(uriInfo.getAbsolutePathBuilder().path(name).build()).build();
		}

		@GET
		@Path("any/text")
		@Produces
		public String anyText() {
			return "text";
		}

		@GET
		@Path("any/bytes")
		@Produces
		public byte[] anyBytes() {
			return new byte[] { 1 };
		}

		@GET
		@Path("any/application")
		@Produces("application/*")
		public String anyApplication() {
			return "text";
		}

		@GET
		@Path("any/error")
		@Produces
		public Response anyError() {
			return Response.status(400).entity("wrong").build();
		}

		@POST
		@Path("form")
		public String form(@FormParam("a") String a, Form form) {
			return a + form.asMap().getFirst("b");
		}

		@POST
		@Path("upload")
		@Consumes(MediaType.MULTIPART_FORM_DATA)
		public String upload(List<EntityPart> parts) throws IOException {
			StringBuilder sb = new StringBuilder();
			for (EntityPart part : parts) {
				sb.append(part.getName()).append('=').append(part.getFileName().orElse("-")).append('=')
						.append(part.getContent(String.class)).append(';');
			}
			return sb.toString();
		}

		@POST
		@Path("file")
		public String file(File file) {
			return file.getPath() + ' ' + file.length();
		}

		@GET
		@Path("error")
		public String error() {
			throw new IllegalArgumentException("secret details");
		}

		@GET
		@Path("mapped")
		public String mapped() {
			throw new UnsupportedOperationException();
		}

		@GET
		@Path("broken")
		public StreamingOutput broken() {
			return out -> {
				out.write(new byte[20_000]);
				throw new IOException("broken");
			};
		}

		@GET
		@Path("async")
		public void async(@Suspended AsyncResponse response) {
			Thread.startVirtualThread(() -> response.resume("later"));
		}

		@GET
		@Path("timeout")
		public void timeout(@Suspended AsyncResponse response) {
			response.setTimeout(20, TimeUnit.MILLISECONDS);
		}

		@GET
		@Path("stage")
		public CompletionStage<String> stage() {
			return CompletableFuture.supplyAsync(() -> "stage");
		}

		@Path("sub")
		public Sub sub() {
			return new Sub();
		}

		@GET
		@Path("events")
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public void events(@Context SseEventSink sink, @Context Sse sse) {
			try (sink) {
				sink.send(sse.newEvent("one"));
				sink.send(sse.newEventBuilder().name("n").id("7").data("a\nb").build());
			} catch (IOException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	public static class Sub {
		@GET
		@Path("{rest:.*}")
		public String rest(@PathParam("rest") String rest) {
			return "sub " + rest;
		}
	}

	public static class Mapper implements ExceptionMapper<UnsupportedOperationException> {
		@Override
		public Response toResponse(UnsupportedOperationException e) {
			return Response.status(418).entity("teapot").build();
		}
	}

	public static class Filter implements ContainerResponseFilter {
		@Override
		public void filter(ContainerRequestContext request, ContainerResponseContext response) {
			response.getHeaders().add("X-Filter", request.getMethod());
		}
	}

	public static class App extends Application {
		@Override
		public Set<Class<?>> getClasses() {
			return Set.of(Things.class, Mapper.class, Filter.class);
		}
	}

	private static SeBootstrap.Instance server;
	private static Client client;

	@BeforeAll
	static void start() throws Exception {
		server = SeBootstrap.start(App.class, SeBootstrap.Configuration.builder().port(0).rootPath("api").build())
				.toCompletableFuture().get(5, TimeUnit.SECONDS);
		client = ClientBuilder.newClient();
	}

	@AfterAll
	static void stop() throws Exception {
		client.close();
		server.stop().toCompletableFuture().get(5, TimeUnit.SECONDS);
	}

	private static WebTarget target(String path) {
		return client.target(server.configuration().baseUri()).path(path);
	}

	@Test
	void parameters() {
		assertEquals("10:[]", target("things").request().get(String.class));
		assertEquals("5:[a, b]",
				target("things").queryParam("size", 5).request().header("X-Tag", "a").header("X-Tag", "b").get(String.class));
		assertEquals("thing 3 /things/{id}", target("things/3").request().get(String.class));
		assertThrows(NotFoundException.class, () -> target("things/x").request().get(String.class));
	}

	@Test
	void entities() throws IOException {
		Response created = target("things").request().post(Entity.text("new"));
		assertEquals(201, created.getStatus());
		assertEquals(target("things/new").getUri(), created.getLocation());
		assertEquals("12", target("things/form").request().post(Entity.form(new Form("a", "1").param("b", "2")), String.class));
		InputStream stream = new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8));
		GenericEntity<List<EntityPart>> parts = new GenericEntity<>(
				List.of(EntityPart.withName("x").content("text").build(),
						EntityPart.withName("f").fileName("../../etc/a.txt").content(stream).build())) {
		};
		assertEquals("x=-=text;f=a.txt=content;",
				target("things/upload").request().post(Entity.entity(parts, MediaType.MULTIPART_FORM_DATA), String.class));
	}

	@Test
	void headAndOptions() {
		Response head = target("things/3").request().head();
		assertEquals(200, head.getStatus());
		assertEquals("20", head.getHeaderString("Content-Length"));
		assertFalse(head.hasEntity());
		Response options = target("things").request().options();
		assertEquals(Set.of("GET", "HEAD", "POST", "OPTIONS"), options.getAllowedMethods());
		Response notAllowed = target("things").request().delete();
		assertEquals(405, notAllowed.getStatus());
		assertTrue(notAllowed.getAllowedMethods().contains("POST"));
	}

	@Test
	void negotiation() {
		assertEquals(415, target("things").request().post(Entity.json("{}")).getStatus());
		assertEquals(406, target("things").request(MediaType.APPLICATION_JSON).get().getStatus());
	}

	@Test
	void errorsDiscloseNothing() {
		Response error = target("things/error").request().get();
		assertEquals(500, error.getStatus());
		assertNotNull(error.getHeaderString("X-Error-Id"));
		assertEquals("", error.readEntity(String.class));
		Response mapped = target("things/mapped").request().get();
		assertEquals(418, mapped.getStatus());
		assertEquals("teapot", mapped.readEntity(String.class));
	}

	@Test
	void incompleteResponseIsDetected() {
		assertThrows(Exception.class, () -> target("things/broken").request().get(byte[].class));
	}

	@Test
	void asynchronous() {
		assertEquals("later", target("things/async").request().get(String.class));
		assertEquals("stage", target("things/stage").request().rx().get(String.class).toCompletableFuture().join());
		assertEquals(503, target("things/timeout").request().get().getStatus());
	}

	@Test
	void subResources() {
		assertEquals("sub a/b", target("things/sub/a/b").request().get(String.class));
	}

	@Test
	void events() throws InterruptedException {
		List<String> received = new CopyOnWriteArrayList<>();
		CountDownLatch latch = new CountDownLatch(2);
		try (SseEventSource source = SseEventSource.target(target("things/events")).reconnectingEvery(1, TimeUnit.HOURS).build()) {
			source.register(e -> {
				received.add(e.getName() + e.getId() + e.readData());
				latch.countDown();
			});
			source.open();
			assertTrue(latch.await(5, TimeUnit.SECONDS));
		}
		assertEquals(List.of("nullnullone", "n7a\nb"), received);
	}

	@Test
	void secureDefaults() {
		assertEquals("localhost", server.configuration().host());
		Response response = target("things").request().get();
		assertEquals("nosniff", response.getHeaderString("X-Content-Type-Options"));
		assertEquals("no-store", response.getHeaderString("Cache-Control"));
		assertEquals("GET", response.getHeaderString("X-Filter"));
		assertNull(response.getHeaderString("Server"));
		assertEquals(405, target("things").request().trace().getStatus());
		assertEquals(413, target("things").request().post(Entity.text("x".repeat(1024 * 1024 + 1))).getStatus());
		InputStream chunked = new ByteArrayInputStream(new byte[1024 * 1024 + 1]);
		assertEquals(413, target("things").request().post(Entity.entity(chunked, MediaType.TEXT_PLAIN)).getStatus());
	}

	/** Sends bytes a proper client would not send. */
	private static int raw(String request) throws IOException {
		URI base = server.configuration().baseUri();
		try (Socket socket = new Socket(base.getHost(), base.getPort())) {
			socket.setSoTimeout(5000);
			socket.getOutputStream().write(request.replace("\n", "\r\n").getBytes(StandardCharsets.ISO_8859_1));
			byte[] status = socket.getInputStream().readNBytes(12);
			return Integer.parseInt(new String(status, StandardCharsets.ISO_8859_1).substring(9));
		}
	}

	@Test
	void malformedRequests() throws IOException {
		String local = "Host: localhost\nConnection: close\n\n";
		assertEquals(200, raw("GET /api/things HTTP/1.1\n" + local));
		assertEquals(200, raw("GET /api/x/%2e%2e/things HTTP/1.1\n" + local));
		assertEquals(404, raw("GET /api/../things HTTP/1.1\n" + local));
		assertEquals(400, raw("GET /api/things/%zz HTTP/1.1\n" + local));
		assertEquals(400, raw("GET /api/things/%00 HTTP/1.1\n" + local));
		assertEquals(421, raw("GET /api/things HTTP/1.1\nHost: evil.example\nConnection: close\n\n"));
		assertEquals(400, raw("GET /api/things HTTP/1.1\nHost: local<host\nConnection: close\n\n"));
		assertEquals(400, raw("POST /api/things HTTP/1.1\nContent-Length: 1\nTransfer-Encoding: chunked\n" + local + "0\n\n"));
	}

	/**
	 * A method which produces anything and a client which accepts anything: the specification names
	 * application/octet-stream. The one type of the writers for the entity is taken instead, if there is exactly one.
	 */
	@Test
	void wildcardIsReplacedByTheOnlyTypeOfTheWriters() {
		assertEquals(MediaType.TEXT_PLAIN_TYPE, target("things/any/text").request().get().getMediaType());
		Response error = target("things/any/error").request().get();
		assertEquals(400, error.getStatus());
		assertEquals(MediaType.TEXT_PLAIN_TYPE, error.getMediaType());
		assertEquals("wrong", error.readEntity(String.class));
		assertEquals(MediaType.APPLICATION_OCTET_STREAM_TYPE, target("things/any/bytes").request().get().getMediaType());
		// the type of the writer does not fit what the method produces
		assertEquals(MediaType.APPLICATION_OCTET_STREAM_TYPE, target("things/any/application").request().get().getMediaType());
		// the client refuses the type of the writer
		assertEquals(MediaType.APPLICATION_OCTET_STREAM_TYPE,
				target("things/any/text").request().header("Accept", "*/*, text/plain;q=0").get().getMediaType());
		// nothing changes for a client which says what it wants
		assertEquals(MediaType.TEXT_HTML_TYPE, target("things/any/text").request(MediaType.TEXT_HTML).get().getMediaType());
	}

	@Test
	void genericTypes() {
		assertEquals("10:[]", target("things").request().get(new GenericType<String>() {
		}));
	}

	@Test
	void temporaryFileOfAnEntityIsDeletedWithTheRequest() throws Exception {
		try (WatchService deleted = FileSystems.getDefault().newWatchService()) {
			Paths.get(System.getProperty("java.io.tmpdir")).register(deleted, StandardWatchEventKinds.ENTRY_DELETE);
			String[] answer = target("things/file").request().post(Entity.entity("content", MediaType.APPLICATION_OCTET_STREAM),
					String.class).split(" ");
			assertEquals("7", answer[1]);
			File file = new File(answer[0]);
			// the response can arrive before the server has released the request
			long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (file.exists() && System.nanoTime() < end) {
				WatchKey key = deleted.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS);
				if (key != null) {
					key.pollEvents();
					key.reset();
				}
			}
			assertFalse(file.exists());
		}
	}

	/** A request which waits until the test lets it go. */
	@Path("slow")
	public static class Slow {

		static final CountDownLatch ENTERED = new CountDownLatch(1);
		static final CountDownLatch RELEASE = new CountDownLatch(1);

		@GET
		public String get() throws InterruptedException {
			ENTERED.countDown();
			RELEASE.await(20, TimeUnit.SECONDS);
			return "done";
		}
	}

	public static class SlowApp extends Application {
		@Override
		public Set<Class<?>> getClasses() {
			return Set.of(Slow.class);
		}
	}

	/** The time which running requests get is a setting here as everywhere else. */
	@Test
	void stopWaitsAsLongAsConfigured() throws Exception {
		SeBootstrap.Instance slow = SeBootstrap
				.start(SlowApp.class, SeBootstrap.Configuration.builder().port(0).property("sjrws.shutdown.timeout", 20).build())
				.toCompletableFuture().get(5, TimeUnit.SECONDS);
		CompletableFuture<String> response = CompletableFuture
				.supplyAsync(() -> client.target(slow.configuration().baseUri()).path("slow").request().get(String.class));
		assertTrue(Slow.ENTERED.await(5, TimeUnit.SECONDS));
		CompletableFuture<SeBootstrap.Instance.StopResult> stop = slow.stop().toCompletableFuture();
		// longer than a server waits which ignores the setting
		assertThrows(TimeoutException.class, () -> stop.get(1500, TimeUnit.MILLISECONDS));
		Slow.RELEASE.countDown();
		assertEquals("done", response.get(5, TimeUnit.SECONDS));
		stop.get(5, TimeUnit.SECONDS);
	}

	/** Nobody may believe that TLS is on when it is not: here only the protocol switches it on. */
	@Test
	void tlsPropertiesOfTheWhiteboardAreRejected() {
		SeBootstrap.Configuration configuration = SeBootstrap.Configuration.builder().port(0)
				.property("sjrws.tls.keystore", "/nowhere").build();
		ExecutionException failure = assertThrows(ExecutionException.class,
				() -> SeBootstrap.start(App.class, configuration).toCompletableFuture().get(5, TimeUnit.SECONDS));
		assertTrue(failure.getCause() instanceof IllegalArgumentException, () -> String.valueOf(failure.getCause()));
		assertTrue(failure.getCause().getMessage().contains("sjrws.tls.keystore"), failure.getCause().getMessage());
	}
}
