/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import com.sun.management.ThreadMXBean;

import org.gecko.sjrws.common.Config;
import org.gecko.sjrws.common.Injector;
import org.gecko.sjrws.common.InvalidComponentException;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.spi.InjectionProvider;
import org.gecko.sjrws.spi.InjectionProvider.Lease;
import org.junit.jupiter.api.Test;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NameBinding;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.CompletionCallback;
import jakarta.ws.rs.container.ConnectionCallback;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/** The request processing without a transport: name bindings, lifecycles, callbacks and what is logged. */
class RequestProcessingTest {

	/** Collects what the server logs. */
	private static final class Log extends Handler implements AutoCloseable {

		private final Logger logger = Logger.getLogger("org.gecko.sjrws");
		private final List<LogRecord> records = new CopyOnWriteArrayList<>();

		Log() {
			logger.addHandler(this);
		}

		@Override
		public void publish(LogRecord record) {
			records.add(record);
		}

		boolean has(Level level, String part) {
			return records.stream().anyMatch(r -> r.getLevel() == level && r.getMessage().contains(part));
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

	@NameBinding
	@Retention(RetentionPolicy.RUNTIME)
	@Target({ ElementType.TYPE, ElementType.METHOD })
	public @interface Secured {
	}

	@Secured
	public static class Guard implements ContainerRequestFilter {

		@Override
		public void filter(ContainerRequestContext context) {
			context.abortWith(Response.status(401).build());
		}
	}

	public interface Api {

		@GET
		@Path("data")
		String data();
	}

	@Path("iface")
	public static class ApiImpl implements Api {

		@Secured
		@Override
		public String data() {
			return "secret";
		}
	}

	@Secured
	public interface SecuredApi {
	}

	@Path("ifacetype")
	public static class SecuredApiImpl implements SecuredApi {

		@GET
		public String get() {
			return "secret";
		}
	}

	@Path("base")
	@Secured
	public static class SecuredBase {

		@GET
		public String get() {
			return "secret";
		}
	}

	public static class Derived extends SecuredBase {
	}

	@Path("open")
	public static class Open {

		@GET
		public String get() {
			return "public";
		}
	}

	public static class NoConverter {
	}

	@Path("bad")
	public static class BadParameter {

		@GET
		public String conv(@QueryParam("x") NoConverter x) {
			return "never";
		}
	}

	@Path("p")
	public static class Params {

		@GET
		@Path("int/{id}")
		public String id(@QueryParam("n") int n) {
			return "n " + n;
		}

		@GET
		@Path("ctx")
		public void ctx(@Context UriInfo info, @Suspended AsyncResponse response) {
			Thread.startVirtualThread(() -> {
				try {
					response.resume("path " + info.getPath());
				} catch (RuntimeException e) {
					response.resume("failed " + e);
				}
			});
		}

		@GET
		@Path("resumeThrow")
		public void resumeThrow(@Suspended AsyncResponse response) {
			response.resume("fine");
			throw new IllegalStateException("failure after resume");
		}

		@GET
		@Path("neg")
		@Produces("text/plain")
		public String plain(@Context HttpHeaders headers) {
			return "same " + (headers.getAcceptableMediaTypes() == headers.getAcceptableMediaTypes());
		}

		@GET
		@Path("neg")
		@Produces("application/json;qs=0.5")
		public String json() {
			return "\"json\"";
		}

		@GET
		@Path("broken")
		public String broken() {
			throw new IllegalStateException("for the mapper");
		}

		@GET
		@Path("stage")
		public CompletionStage<String> stage() {
			CompletableFuture<String> future = CompletableFuture.completedFuture("staged");
			// a stage which, as the interface allows, cannot be converted to a CompletableFuture
			return (CompletionStage<String>) Proxy.newProxyInstance(CompletionStage.class.getClassLoader(),
					new Class<?>[] { CompletionStage.class }, (proxy, method, arguments) -> {
						if (method.getName().equals("toCompletableFuture")) {
							throw new UnsupportedOperationException();
						}
						return method.invoke(future, arguments);
					});
		}
	}

	@Path("uris")
	public static class Uris {

		@GET
		@Path("{name}")
		public String get(@Context UriInfo info, @PathParam("name") String name) {
			return name + " " + info.getRequestUri() + " " + info.getAbsolutePath() + " " + info.getBaseUri() + " "
					+ info.getQueryParameters().getFirst("a") + " " + info.getQueryParameters(false).getFirst("a");
		}

		@POST
		@Path("echo")
		@Consumes("text/plain")
		public String echo(String text) {
			return text;
		}

		@POST
		@Path("ignore")
		public String ignore() {
			return "ignored";
		}
	}

	@Path("sp ace")
	public static class Space {

		@GET
		@Path("in ner/{id}")
		public String get(@PathParam("id") String id) {
			return "space " + id;
		}
	}

	@Path("{tenant}/things")
	public static class Variable {

		@GET
		public String get(@PathParam("tenant") String tenant) {
			return "things of " + tenant;
		}
	}

	public static class BrokenMapper implements ExceptionMapper<IllegalStateException> {

		@Override
		public Response toResponse(IllegalStateException exception) {
			throw new IllegalArgumentException("the mapper fails");
		}
	}

	static volatile AsyncResponse pending;
	static final AtomicInteger CALLBACKS = new AtomicInteger();

	@Path("async")
	public static class Async {

		@GET
		@Path("cb")
		public void callbacks(@Suspended AsyncResponse response) {
			response.register((ConnectionCallback) r -> {
				throw new IllegalStateException("the connection callback fails");
			});
			response.register((ConnectionCallback) r -> CALLBACKS.incrementAndGet());
			response.register((CompletionCallback) t -> {
				throw new IllegalStateException("the completion callback fails");
			});
			response.register((CompletionCallback) t -> CALLBACKS.incrementAndGet());
			pending = response;
		}

		@GET
		@Path("wait")
		public void suspended(@Suspended AsyncResponse response) {
			pending = response;
		}

		/** Never completed. */
		@GET
		@Path("stage")
		public CompletionStage<String> stage() {
			return new CompletableFuture<>();
		}
	}

	/** Shared by all requests, so its field gets a proxy. */
	@Path("timeout")
	public static class Timeouts {

		@Context
		UriInfo info;

		@GET
		public void get(@Suspended AsyncResponse response) {
			response.setTimeoutHandler(r -> r.resume("timeout of " + info.getPath()));
			response.setTimeout(1, TimeUnit.MILLISECONDS);
		}
	}

	public static class Unwritable {
	}

	public static class PathFilter implements ContainerResponseFilter {

		@Context
		UriInfo info;

		@Override
		public void filter(ContainerRequestContext request, ContainerResponseContext response) throws IOException {
			response.getHeaders().putSingle("X-Path", info.getPath());
		}
	}

	static volatile SseEventSink lastSink;

	@Path("sse")
	public static class Events {

		@GET
		@Path("unwritable")
		@Produces("text/event-stream")
		public void unwritable(@Context SseEventSink sink, @Context Sse sse) {
			sink.send(sse.newEventBuilder().data(Unwritable.class, new Unwritable()).build());
		}

		@GET
		@Path("thread")
		@Produces("text/event-stream")
		public void thread(@Context SseEventSink sink, @Context Sse sse) throws InterruptedException {
			lastSink = sink;
			Thread.startVirtualThread(() -> sink.send(sse.newEventBuilder().data("hello").build())).join();
		}

		@GET
		@Path("open")
		@Produces("text/event-stream")
		public void open(@Context SseEventSink sink) {
			lastSink = sink;
		}
	}

	static final List<String> LIFE = new CopyOnWriteArrayList<>();

	@Path("life")
	public static class Life {

		@Context
		UriInfo info;

		@PostConstruct
		void init() {
			LIFE.add("init " + info.getPath());
		}

		@PreDestroy
		void end() {
			LIFE.add("end");
		}

		@GET
		public String get() {
			LIFE.add("get");
			return "ok";
		}
	}

	public static class LifeFilter implements ContainerResponseFilter {

		@PostConstruct
		void init() {
			LIFE.add("filter init");
		}

		@PreDestroy
		void end() {
			LIFE.add("filter end");
		}

		@Override
		public void filter(ContainerRequestContext request, ContainerResponseContext response) {
			// only its lifecycle matters
		}
	}

	@Path("things")
	public static class Template {

		@GET
		@Path("{id}")
		public String get(@Context UriInfo info) {
			return info.getMatchedResourceTemplate();
		}
	}

	@ApplicationPath("api")
	public static class ApiApplication extends Application {

		@Override
		public Set<Class<?>> getClasses() {
			return Set.of(Template.class);
		}
	}

	/** A singleton whose injection takes time, as long as the test wants. */
	@Path("slow")
	public static class SlowInjection {

		final AtomicInteger injections = new AtomicInteger();
		final CountDownLatch injecting = new CountDownLatch(1);
		final CountDownLatch proceed = new CountDownLatch(1);

		@Context
		public void setUriInfo(UriInfo info) throws InterruptedException {
			injections.incrementAndGet();
			injecting.countDown();
			proceed.await(10, TimeUnit.SECONDS);
		}

		@GET
		public String get() {
			return "ok";
		}
	}

	public interface Service {
	}

	public static class SharedWithOptional {

		@Inject
		Optional<Service> service;
	}

	private static Application application(Set<Class<?>> classes, Object... singletons) {
		return new Application() {

			@Override
			public Set<Class<?>> getClasses() {
				return classes;
			}

			@Override
			@SuppressWarnings("deprecation")
			public Set<Object> getSingletons() {
				return Set.of(singletons);
			}
		};
	}

	private static Router router(ApplicationHandler handler) {
		return router(handler, Map.of());
	}

	private static Router router(ApplicationHandler handler, Map<String, Object> options) {
		Router router = new Router(ServerOptions.of(options));
		router.setApplications(List.of(handler));
		return router;
	}

	private static Router router(Class<?>... classes) {
		return router(ApplicationHandler.of(application(Set.of(classes)), ""));
	}

	private static FakeExchange get(Router router, String target) {
		FakeExchange exchange = new FakeExchange("GET", target);
		router.handle(exchange);
		return exchange;
	}

	@Test
	void nameBindingOfTheImplementingMethodIsUsed() {
		Router router = router(Guard.class, ApiImpl.class, Open.class);
		assertEquals(401, get(router, "/iface/data").status);
		assertEquals(200, get(router, "/open").status);
	}

	@Test
	void nameBindingOfSuperclassAndInterfaceIsUsed() {
		Router router = router(Guard.class, Derived.class, SecuredApiImpl.class);
		assertEquals(401, get(router, "/base").status);
		assertEquals(401, get(router, "/ifacetype").status);
	}

	@Test
	void failingCallbacksDoNotLeakTheRequest() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Async.class)), "");
		Router router = router(handler);
		CALLBACKS.set(0);
		FakeExchange exchange = new FakeExchange("GET", "/async/cb");
		exchange.failWrites = true;
		router.handle(exchange);
		pending.resume("x".repeat(100_000));
		assertTrue(exchange.await().aborted, exchange.toString());
		assertEquals(2, CALLBACKS.get(), "the callbacks after the failing ones");
		CountDownLatch idle = new CountDownLatch(1);
		router.setApplications(List.of());
		handler.retire(idle::countDown);
		assertTrue(idle.await(10, TimeUnit.SECONDS), "the request is still counted as running");
	}

	private static void assertIdle(Router router, ApplicationHandler handler) throws InterruptedException {
		CountDownLatch idle = new CountDownLatch(1);
		router.setApplications(List.of());
		handler.retire(idle::countDown);
		assertTrue(idle.await(10, TimeUnit.SECONDS), "the request is still counted as running");
	}

	/** Nobody waits for the response, so the request must not keep anything until the application answers it. */
	@Test
	void clientWhichIsGoneEndsASuspendedRequest() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Async.class)), "");
		Router router = router(handler);
		CALLBACKS.set(0);
		FakeExchange exchange = get(router, "/async/cb");
		AsyncResponse response = pending;
		assertTrue(response.isSuspended());
		exchange.disconnect();
		assertTrue(exchange.await().aborted, exchange.toString());
		assertEquals(-1, exchange.status);
		assertEquals(2, CALLBACKS.get(), "connection and completion callback");
		assertFalse(response.isSuspended());
		assertFalse(response.isCancelled());
		assertFalse(response.resume("too late"));
		assertIdle(router, handler);
	}

	@Test
	void clientWhichIsGoneEndsAnEventStream() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Events.class)), "");
		Router router = router(handler);
		FakeExchange exchange = get(router, "/sse/open");
		exchange.awaitFlush();
		SseEventSink sink = lastSink;
		assertFalse(sink.isClosed());
		exchange.disconnect();
		assertTrue(exchange.await().aborted, exchange.toString());
		assertTrue(sink.isClosed());
		assertIdle(router, handler);
	}

	/** As if the bundle of a writer was stopped: its class cannot be loaded any more. */
	public static class BrokenWriter implements MessageBodyWriter<Unwritable> {

		@Override
		public boolean isWriteable(Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType) {
			return type == Unwritable.class;
		}

		@Override
		public void writeTo(Unwritable t, Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType,
				MultivaluedMap<String, Object> headers, OutputStream out) {
			throw new NoClassDefFoundError("org/example/Stopped");
		}
	}

	@Test
	void errorOfAWriterEndsAnEventStream() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Events.class, BrokenWriter.class)), "");
		Router router = router(handler);
		assertTrue(get(router, "/sse/unwritable").await().aborted);
		assertIdle(router, handler);
	}

	/** The application finds this in its log, so it has to say who ended the stream. */
	@Test
	void sinkOfAnEndedStreamNamesTheCause() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Events.class)), "");
		Router router = router(handler);
		OutboundSseEvent event = new OutboundEvent.Builder().data("x").build();

		FakeExchange exchange = get(router, "/sse/open");
		exchange.awaitFlush();
		SseEventSink sink = lastSink;
		exchange.disconnect();
		exchange.await();
		String message = assertThrows(IllegalStateException.class, () -> sink.send(event)).getMessage();
		assertTrue(message.contains("the client closed the connection"), message);

		exchange = get(router, "/sse/open");
		exchange.awaitFlush();
		SseEventSink removed = lastSink;
		handler.disconnect(true);
		assertFalse(exchange.await().aborted, exchange.toString());
		message = assertThrows(IllegalStateException.class, () -> removed.send(event)).getMessage();
		assertTrue(message.contains("an extension which was there when the stream began was removed"), message);
		assertIdle(router, handler);
	}

	@Test
	void clientWhichIsGoneEndsAPendingResult() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Async.class)), "");
		Router router = router(handler);
		FakeExchange exchange = get(router, "/async/stage");
		assertTrue(exchange.suspended);
		exchange.disconnect();
		assertTrue(exchange.await().aborted, exchange.toString());
		assertIdle(router, handler);
	}

	/** An application which never answers must not keep requests for ever. */
	@Test
	void suspendedRequestWithoutTimeoutGetsTheOneOfTheServer() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Async.class)), "");
		Router router = router(handler, Map.of(ServerOptions.SUSPEND_TIMEOUT, 1));
		try (Log log = new Log()) {
			FakeExchange suspended = get(router, "/async/wait");
			FakeExchange stage = get(router, "/async/stage");
			assertEquals(503, suspended.await().status);
			assertEquals(503, stage.await().status);
			assertTrue(suspended.closed && stage.closed);
			assertTrue(log.has(Level.WARNING, "Resume every AsyncResponse"));
			assertTrue(log.has(Level.WARNING, "Complete every result"));
		}
		assertIdle(router, handler);
	}

	/** The timeout of the application replaces the one of the server, also if it is none at all. */
	@Test
	void timeoutOfTheApplicationHasPrecedence() throws InterruptedException {
		Router router = router(ApplicationHandler.of(application(Set.of(Async.class)), ""), Map.of(ServerOptions.SUSPEND_TIMEOUT, 1));
		FakeExchange exchange = get(router, "/async/wait");
		AsyncResponse response = pending;
		assertTrue(response.setTimeout(0, TimeUnit.SECONDS));
		FakeExchange other = get(router, "/async/wait");
		assertEquals(503, other.await().status);
		assertTrue(response.isSuspended(), "ended by a timeout which was replaced");
		assertTrue(response.resume("late"));
		assertEquals("late", exchange.await().text());
	}

	@Test
	void failingIdleCallbackDoesNotHitTheLastRequest() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Async.class)), "");
		Router router = router(handler);
		FakeExchange exchange = get(router, "/async/wait");
		try (Log log = new Log()) {
			handler.retire(() -> {
				throw new IllegalStateException("the clean-up fails");
			});
			assertTrue(pending.resume("done"));
			assertTrue(exchange.await().closed, exchange.toString());
			assertEquals("done", exchange.text());
			assertTrue(log.has(Level.SEVERE, "could not be cleaned up"));
		}
	}

	@Test
	void eventFromAnotherThreadPassesTheResponseFilters() throws Exception {
		Router router = router(Events.class, PathFilter.class);
		FakeExchange exchange = get(router, "/sse/thread");
		exchange.awaitFlush();
		assertEquals("/sse/thread", exchange.responseHeader("X-Path"));
		assertFalse(lastSink.isClosed());
		lastSink.close();
		assertTrue(exchange.await().closed, exchange.toString());
		assertEquals("data: hello\n\n", exchange.text());
	}

	@Test
	void failureWhichEndsAnEventStreamIsLogged() throws InterruptedException {
		Router router = router(Events.class);
		try (Log log = new Log()) {
			FakeExchange exchange = get(router, "/sse/unwritable");
			assertTrue(exchange.await().aborted, exchange.toString());
			assertTrue(log.has(Level.WARNING, "event stream"), "the reason must be in the log");
		}
	}

	@Test
	void parameterWithoutConverterIsReportedAtSetUpAndFailsItsRequests() {
		try (Log log = new Log()) {
			// the application is set up: a ParamConverterProvider can still come, and the OSGi TCK demands it
			Router router = router(BadParameter.class);
			assertTrue(log.has(Level.WARNING, NoConverter.class.getName()) && log.has(Level.WARNING, "BadParameter.conv")
					&& log.has(Level.WARNING, "QueryParam"));
			FakeExchange exchange = get(router, "/bad?x=1");
			assertEquals(500, exchange.status);
			String id = exchange.responseHeader(ApplicationHandler.ERROR_ID);
			assertTrue(id != null && log.has(Level.SEVERE, id), exchange.toString());
		}
	}

	@Test
	void errorOfTheFrameworkHasAnIdInTheLog() {
		Router router = router(Params.class, BrokenMapper.class);
		try (Log log = new Log()) {
			FakeExchange exchange = get(router, "/p/broken");
			assertEquals(500, exchange.status);
			String id = exchange.responseHeader(ApplicationHandler.ERROR_ID);
			assertTrue(id != null && log.has(Level.SEVERE, id), exchange.toString());
		}
	}

	@Test
	void failureAfterResumeIsLogged() {
		Router router = router(Params.class);
		try (Log log = new Log()) {
			FakeExchange exchange = get(router, "/p/resumeThrow");
			assertEquals("fine", exchange.text());
			assertTrue(log.has(Level.WARNING, "resumeThrow"), "the failure must be in the log");
		}
	}

	@Test
	void acceptHeaderIsLimitedAndParsedOnce() {
		Router router = router(Params.class);
		String most = "text/plain" + ",text/plain".repeat(ServerRequest.MAX_ACCEPT - 1);
		FakeExchange accepted = new FakeExchange("GET", "/p/neg").header("Accept", most);
		router.handle(accepted);
		assertEquals(200, accepted.status);
		assertEquals("same true", accepted.text());
		FakeExchange rejected = new FakeExchange("GET", "/p/neg").header("Accept", most + ",text/plain");
		router.handle(rejected);
		assertEquals(400, rejected.status);
	}

	@Test
	void contextParameterWorksInAThreadOfTheApplication() throws InterruptedException {
		Router router = router(Params.class);
		assertEquals("path /p/ctx", get(router, "/p/ctx").await().text());
	}

	@Test
	void timeoutHandlerCanUseTheContext() throws InterruptedException {
		Router router = router(ApplicationHandler.of(application(Set.of(), new Timeouts()), ""));
		FakeExchange exchange = get(router, "/timeout").await();
		assertEquals("timeout of /timeout", exchange.text(), exchange.toString());
	}

	@Test
	void eventSentWhileTheSinkClosesIsCompleted() throws Exception {
		Router router = router(Events.class);
		Sse sse = (Sse) ApplicationHandler.of(application(Set.of()), "").lookup(Sse.class);
		for (int i = 0; i < 200; i++) {
			FakeExchange exchange = get(router, "/sse/open");
			SseEventSink sink = lastSink;
			List<CompletionStage<?>> sent = new ArrayList<>();
			Thread sender = Thread.startVirtualThread(() -> {
				try {
					for (;;) {
						sent.add(sink.send(sse.newEvent("x")));
					}
				} catch (IllegalStateException e) {
					// closed, as announced
				}
			});
			sink.close();
			sender.join();
			exchange.await();
			for (CompletionStage<?> stage : sent) {
				// completed or failed, but never left open
				stage.handle((value, failure) -> value).toCompletableFuture().get(10, TimeUnit.SECONDS);
			}
		}
	}

	private static void assertSent(CompletionStage<?> stage) throws Exception {
		stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
	}

	/** An application which sends one event after the other has each of them at the client before the next. */
	@Test
	void everyEventIsFlushedWhenItIsSent() throws Exception {
		Router router = router(Events.class);
		Sse sse = (Sse) ApplicationHandler.of(application(Set.of()), "").lookup(Sse.class);
		FakeExchange exchange = get(router, "/sse/open").awaitFlush();
		SseEventSink sink = lastSink;
		StringBuilder expected = new StringBuilder();
		for (int i = 0; i < 3; i++) {
			int flushes = exchange.flushes.get();
			CompletionStage<?> sent = sink.send(sse.newEvent("e" + i));
			assertTrue(sent.toCompletableFuture().isDone(), "event " + i);
			assertEquals(flushes + 1, exchange.flushes.get(), "event " + i);
			assertEquals(expected.append("data: e").append(i).append("\n\n").toString(), exchange.text());
		}
		sink.close();
		exchange.await();
	}

	/**
	 * Events which were sent while the client did not take the one before are written together. None of them
	 * is reported as sent before the flush, and one which cannot be written does not take the others with it.
	 */
	@Test
	void eventsWhichWaitForTheClientAreSentWithOneFlush() throws Exception {
		Router router = router(Events.class);
		Sse sse = (Sse) ApplicationHandler.of(application(Set.of()), "").lookup(Sse.class);
		FakeExchange exchange = get(router, "/sse/open").awaitFlush();
		SseEventSink sink = lastSink;
		int flushes = exchange.flushes.get();
		exchange.slow = new Semaphore(0);
		CompletableFuture<CompletionStage<?>> first = new CompletableFuture<>();
		Thread.startVirtualThread(() -> first.complete(sink.send(sse.newEvent("first"))));
		assertTrue(exchange.held.tryAcquire(10, TimeUnit.SECONDS), "the first event is not flushed");
		CompletionStage<?> second = sink.send(sse.newEvent("second"));
		CompletionStage<?> third = sink.send(sse.newEvent("third"));
		CompletionStage<?> unwritable = sink.send(sse.newEventBuilder().data(Unwritable.class, new Unwritable()).build());
		assertFalse(second.toCompletableFuture().isDone());
		exchange.slow.release();
		assertTrue(exchange.held.tryAcquire(10, TimeUnit.SECONDS), "the events which waited are not flushed");
		assertEquals("data: first\n\ndata: second\n\ndata: third\n\n", exchange.text());
		assertFalse(second.toCompletableFuture().isDone(), "reported as sent before the flush");
		assertFalse(third.toCompletableFuture().isDone(), "reported as sent before the flush");
		exchange.slow.release();
		// the thread of the first event has written the others too
		assertSent(first.get(10, TimeUnit.SECONDS));
		assertSent(second);
		assertSent(third);
		assertEquals(flushes + 2, exchange.flushes.get());
		assertThrows(ExecutionException.class, () -> assertSent(unwritable));
		assertTrue(exchange.await().aborted, exchange.toString());
	}

	/** The fields of an event as chapter 9.2 of the HTML standard reads them, whatever line ends the data has. */
	@Test
	void fieldsOfAnEvent() throws Exception {
		Router router = router(Events.class);
		Sse sse = (Sse) ApplicationHandler.of(application(Set.of()), "").lookup(Sse.class);
		FakeExchange exchange = get(router, "/sse/open").awaitFlush();
		SseEventSink sink = lastSink;
		assertSent(sink.send(sse.newEventBuilder().comment("c1\r\nc2").name("n").id("7").reconnectDelay(5).data("a\r\nb\rc\n")
				.build()));
		assertSent(sink.send(sse.newEventBuilder().data("").build()));
		assertSent(sink.send(sse.newEventBuilder().comment("only").build()));
		assertEquals(": c1\n: c2\nevent: n\ndata: a\ndata: b\ndata: c\ndata: \nid: 7\nretry: 5\n\n" + "data: \n\n" + ": only\n\n",
				exchange.text());
		sink.close();
		exchange.await();
	}

	@Test
	void lifecycleCallbacksOfARequestInstance() {
		Router router = router(Life.class);
		LIFE.clear();
		assertEquals("ok", get(router, "/life").text());
		assertEquals(List.of("init /life", "get", "end"), LIFE);
	}

	@Test
	void lifecycleCallbacksOfAProvider() {
		LIFE.clear();
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Open.class, LifeFilter.class)), "");
		assertEquals(List.of("filter init"), LIFE);
		handler.retire(() -> LIFE.add("idle"));
		assertEquals(List.of("filter init", "filter end", "idle"), LIFE);
	}

	@Test
	void matchedTemplateStartsWithThePathOfTheApplication() {
		Router router = router(ApplicationHandler.of(new ApiApplication(), "/context"));
		assertEquals("/api/things/{id}", get(router, "/context/api/things/5").text());
		// the way the whiteboard creates it: the base path replaces the annotation
		Application plain = application(Set.of(Template.class));
		Config config = new Config(RuntimeType.SERVER);
		List<ResourceClass> resources = new ArrayList<>();
		ApplicationHandler.addComponents(plain, config, resources);
		router = router(new ApplicationHandler("/shop", plain, config, resources, List.of()));
		assertEquals("/shop/things/{id}", get(router, "/shop/things/5").text());
	}

	@Test
	void invalidUriIsRejectedLikeEveryInvalidRequest() {
		FakeExchange exchange = get(router(Params.class), "/p/int/1?n=%zz");
		assertEquals(400, exchange.status);
		assertTrue(exchange.closed);
		assertEquals("nosniff", exchange.responseHeader("X-Content-Type-Options"));
	}

	@Test
	void failureOutsideOfTheApplicationIsLoggedAsError() {
		FakeExchange exchange = new FakeExchange("GET", "/p/int/1") {

			@Override
			public String rawQuery() {
				throw new IllegalStateException("a defect of the transport");
			}
		};
		try (Log log = new Log()) {
			router(Params.class).handle(exchange);
			assertTrue(exchange.aborted);
			assertTrue(log.has(Level.SEVERE, "outside of the application"));
		}
	}

	@Test
	void leaseIsAcquiredWithoutLockAndReleaseAfterTheEndRunsAtOnce() {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Open.class)), "");
		ServerRequest request = new ServerRequest(handler, new FakeExchange("GET", "/open"), "/open",
				ServerOptions.of(Map.of()));
		AtomicBoolean locked = new AtomicBoolean();
		AtomicInteger released = new AtomicInteger();
		InjectionProvider.Injection injection = () -> {
			locked.set(Thread.holdsLock(request));
			return new Lease() {

				@Override
				public Object value() {
					return "value";
				}

				@Override
				public void release() {
					released.incrementAndGet();
				}
			};
		};
		assertEquals("value", request.value(injection));
		assertEquals("value", request.value(injection));
		assertFalse(locked.get(), "code of others ran while the request was locked");
		request.release();
		assertEquals(1, released.get());
		request.onRelease(released::incrementAndGet);
		assertEquals(2, released.get(), "an action which comes too late must not be forgotten");
	}

	/** Otherwise a transport keeps the connection, and a transport without a timeout for this keeps it for ever. */
	@Test
	void errorOutsideOfTheApplicationEndsTheExchange() {
		try (Log log = new Log()) {
			FakeExchange exchange = new FakeExchange("GET", "/p/stage") {

				@Override
				public MultivaluedMap<String, String> headers() {
					throw new OutOfMemoryError("thrown on purpose");
				}
			};
			router(Params.class).handle(exchange);
			assertTrue(exchange.aborted);
			assertTrue(log.records.stream().anyMatch(r -> r.getThrown() instanceof OutOfMemoryError), "the error is not logged");
		}
	}

	@Test
	void stageWhichIsNoCompletableFuture() throws InterruptedException {
		FakeExchange exchange = get(router(Params.class), "/p/stage").await();
		assertEquals(200, exchange.status, exchange.toString());
		assertEquals("staged", exchange.text());
	}

	@Test
	void sharedInstanceIsInjectedOnce() throws InterruptedException {
		SlowInjection resource = new SlowInjection();
		Router router = router(ApplicationHandler.of(application(Set.of(), resource), ""));
		Thread first = Thread.ofPlatform().start(() -> get(router, "/slow"));
		assertTrue(resource.injecting.await(10, TimeUnit.SECONDS));
		Thread second = Thread.ofPlatform().start(() -> get(router, "/slow"));
		// the second request either waits for the first one or, which is the defect, injects again
		while (second.getState() != Thread.State.BLOCKED && resource.injections.get() < 2 && second.isAlive()) {
			Thread.onSpinWait();
		}
		resource.proceed.countDown();
		first.join();
		second.join();
		assertEquals(1, resource.injections.get());
	}

	@Test
	void optionalInASharedComponentIsExplained() {
		InjectionProvider provider = (element, owner, type, genericType) -> () -> null;
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> new Injector(t -> null, provider).create(SharedWithOptional.class));
		assertTrue(e.getMessage().contains("Optional is a class") && e.getMessage().contains("must be an interface"),
				e.getMessage());
	}

	/** The URI of a usual request is only parsed when somebody asks for it, which must not change what it is. */
	@Test
	void requestUriIsTheSameWhetherParsedAtOnceOrLater() {
		Router router = router(Uris.class);
		assertEquals("x http://localhost/uris/x?a=1&b=2 http://localhost/uris/x http://localhost/ 1 1",
				get(router, "/uris/x?a=1&b=2").text());
		// with an escape and with characters which only browsers send, such a target is parsed at once
		assertEquals("x y http://localhost/uris/x%20y?a=b%7Cc%7Cd http://localhost/uris/x%20y http://localhost/ b|c|d b%7Cc%7Cd",
				get(router, "/uris/x%20y?a=b%7Cc|d").text());
		assertEquals("x http://localhost/uris/x http://localhost/uris/x http://localhost/ null null", get(router, "/uris/x").text());
		FakeExchange other = new FakeExchange("GET", "/uris/x");
		other.headers().putSingle("Host", "localhost:8080");
		router.handle(other);
		assertEquals("x http://localhost:8080/uris/x http://localhost:8080/uris/x http://localhost:8080/ null null",
				other.text());
	}

	/** What clients send is remembered to parse it once, but clients must not be able to fill the memory with it. */
	@Test
	void rememberedHeadersOfClientsAreLimited() {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Uris.class)), "");
		Router router = router(handler);
		for (int i = 0; i < 200; i++) {
			FakeExchange exchange = new FakeExchange("POST", "/uris/echo").body("text " + i)
					.header("Content-Type", "text/plain;n=" + i).header("Accept", "text/plain;n=" + i + ",*/*;q=0.1");
			exchange.headers().putSingle("Host", "localhost:" + (1000 + i));
			router.handle(exchange);
			assertEquals("text " + i, exchange.text(), exchange.toString());
		}
		assertTrue(handler.remembered() <= 3 * 32, "remembered " + handler.remembered());
		String type = "text/plain;n=" + "x".repeat(200);
		// the first one also brings its origin
		router.handle(new FakeExchange("POST", "/uris/echo").body("large").header("Content-Type", type));
		int before = handler.remembered();
		FakeExchange large = new FakeExchange("POST", "/uris/echo").body("large").header("Content-Type", type + "y");
		router.handle(large);
		assertEquals("large", large.text());
		assertEquals(before, handler.remembered(), "a long header was remembered");
	}

	/** A body which was read up to its announced length is complete: nobody has to read again only to see its end. */
	@Test
	void bodyWhichWasReadIsNotReadAgain() {
		Router router = router(Uris.class);
		AtomicInteger readsAtTheEnd = new AtomicInteger();
		FakeExchange exchange = new FakeExchange("POST", "/uris/echo") {

			@Override
			public InputStream body() {
				return new FilterInputStream(super.body()) {

					@Override
					public int read(byte[] buffer, int offset, int length) throws IOException {
						int n = super.read(buffer, offset, length);
						if (n < 0) {
							readsAtTheEnd.incrementAndGet();
						}
						return n;
					}
				};
			}
		}.body("some text").header("Content-Type", "text/plain");
		router.handle(exchange);
		assertEquals("some text", exchange.text());
		assertEquals(0, readsAtTheEnd.get());
		assertEquals(null, exchange.responseHeader("Connection"));
	}

	/** A body which nobody reads is still dropped before the response, so that it is not taken for the next request. */
	@Test
	void bodyWhichWasNotReadIsStillSkipped() {
		Router router = router(Uris.class);
		AtomicInteger read = new AtomicInteger();
		FakeExchange exchange = new FakeExchange("POST", "/uris/ignore") {

			@Override
			public InputStream body() {
				return new FilterInputStream(super.body()) {

					@Override
					public int read(byte[] buffer, int offset, int length) throws IOException {
						int n = super.read(buffer, offset, length);
						read.addAndGet(Math.max(0, n));
						return n;
					}
				};
			}
		}.body("nobody wants this").header("Content-Type", "text/plain");
		router.handle(exchange);
		assertEquals("ignored", exchange.text());
		assertEquals("nobody wants this".length(), read.get());
		assertEquals(null, exchange.responseHeader("Connection"));
	}

	/** Paths which cannot match are sorted out by their first characters, which must not sort out one that matches. */
	@Test
	void pathsWithEncodedLiteralsAndLeadingVariablesMatch() {
		Router router = router(Space.class, Variable.class, Uris.class);
		assertEquals("space 7", get(router, "/sp%20ace/in%20ner/7").text());
		assertEquals("things of acme", get(router, "/acme/things").text());
		assertEquals(404, get(router, "/sp%20ace/other").status);
		assertEquals(404, get(router, "/urisx/y").status);
	}

	/** A request which is answered does not stay with the timer until its time would have been over. */
	@Test
	void answeredRequestsDoNotWaitForTheTimeoutOfTheServer() throws InterruptedException {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Async.class, Params.class)), "");
		Router router = router(handler, Map.of(ServerOptions.SUSPEND_TIMEOUT, 3600));
		for (int i = 0; i < 50; i++) {
			FakeExchange exchange = get(router, "/async/wait");
			assertEquals(1, router.suspendTimer().waiting());
			assertTrue(pending.resume("done"));
			assertEquals("done", exchange.await().text());
			assertEquals("staged", get(router, "/p/stage").await().text());
		}
		assertEquals(0, router.suspendTimer().waiting());
		FakeExchange own = get(router, "/async/wait");
		assertTrue(pending.setTimeout(1, TimeUnit.HOURS));
		assertEquals(0, router.suspendTimer().waiting(), "the timeout of the application replaces the one of the server");
		assertTrue(pending.cancel());
		assertEquals(503, own.await().status);
		assertIdle(router, handler);
	}

	/** The protection from DNS rebinding of a server on the loopback interface is not switched off by an empty value. */
	@Test
	void emptyValueOfAllowedHostsDoesNotAllowEveryHost() {
		ApplicationHandler handler = ApplicationHandler.of(application(Set.of(Uris.class)), "");
		// the set-up: without the option a foreign name is rejected
		FakeExchange foreign = new FakeExchange("GET", "/uris/x");
		foreign.headers().putSingle("Host", "evil.example");
		router(handler).handle(foreign);
		assertEquals(421, foreign.status);

		Router router = router(handler, Map.of(ServerOptions.ALLOWED_HOSTS, ""));
		assertEquals(200, get(router, "/uris/x").status);
		FakeExchange rebound = new FakeExchange("GET", "/uris/x");
		rebound.headers().putSingle("Host", "evil.example");
		router.handle(rebound);
		assertEquals(421, rebound.status, rebound.toString());
	}

	@Path("forms")
	public static class Forms {

		@POST
		@Path("one")
		public String one(@FormParam("a") String a) {
			return a;
		}

		@POST
		@Path("eight")
		public String eight(@FormParam("a") String a, @FormParam("b") String b, @FormParam("c") String c,
				@FormParam("d") String d, @FormParam("e") String e, @FormParam("f") String f, @FormParam("g") String g,
				@FormParam("h") String h) {
			return a;
		}
	}

	/** @return the bytes which this thread allocates for a request with the form */
	private static long allocatedFor(Router router, String target, String form) {
		ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
		long self = Thread.currentThread().threadId();
		long least = Long.MAX_VALUE;
		for (int i = 0; i < 5; i++) {
			FakeExchange exchange = new FakeExchange("POST", target).body(form).header("Content-Type",
					"application/x-www-form-urlencoded");
			long before = threads.getThreadAllocatedBytes(self);
			router.handle(exchange);
			least = Math.min(least, threads.getThreadAllocatedBytes(self) - before);
			assertEquals("1", exchange.text(), exchange.toString());
		}
		return least;
	}

	@Test
	void formWithTooManyParametersIsRejected() {
		FakeExchange exchange = new FakeExchange("POST", "/forms/one").body("a=1" + "&b".repeat(1000)).header("Content-Type",
				"application/x-www-form-urlencoded");
		router(Forms.class).handle(exchange);
		assertEquals(400, exchange.status, exchange.toString());
	}

	/** The form is parsed once for a request, not once for each parameter which is taken from it. */
	@Test
	void formIsParsedOnceForAllItsParameters() {
		Router router = router(Forms.class);
		StringBuilder form = new StringBuilder("a=1&b=2&c=3&d=4&e=5&f=6&g=7&h=8");
		for (int i = 0; i < 900; i++) {
			form.append("&a-name-of-many-characters-").append(i).append('=').append("value".repeat(8));
		}
		long one = allocatedFor(router, "/forms/one", form.toString());
		long eight = allocatedFor(router, "/forms/eight", form.toString());
		assertTrue(eight < 2 * one, "a form of " + form.length() + " bytes costs " + one + " bytes of allocation with one "
				+ "@FormParam and " + eight + " bytes with eight, which is " + (double) Math.round(10.0 * eight / one) / 10 + " times as much");
	}
}
