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

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.ParamConverter;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ext.WriterInterceptor;
import jakarta.ws.rs.ext.WriterInterceptorContext;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/** Services for the tests. */
final class Resources {

	private Resources() {
	}

	@Path("hello")
	public static class Hello {

		private final String text;

		public Hello(String text) {
			this.text = text;
		}

		@GET
		public String get() {
			return text;
		}
	}

	/** Requests wait until they are released. */
	@Path("slow")
	public static class Slow {

		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);

		@GET
		public String get() throws InterruptedException {
			synchronized (this) {
				if (entered.getCount() == 0) {
					// only the first request is slow, one that asks whether the resource still exists must not wait
					return "again";
				}
				entered.countDown();
			}
			release.await(15, TimeUnit.SECONDS);
			return "done";
		}
	}

	/** Never answers. */
	@Path("async")
	public static class Suspending {

		final CountDownLatch entered = new CountDownLatch(1);

		@GET
		public void get(@Suspended AsyncResponse response) {
			entered.countDown();
		}
	}

	@Path("events")
	public static class Events {

		volatile SseEventSink sink;
		final CountDownLatch entered = new CountDownLatch(1);

		@GET
		@Produces(MediaType.SERVER_SENT_EVENTS)
		public void get(@Context SseEventSink eventSink, @Context Sse sse) {
			sink = eventSink;
			eventSink.send(sse.newEvent("first"));
			entered.countDown();
		}
	}

	/** Unregisters itself while it is used. */
	@Path("suicide")
	public static class SelfRemoving {

		volatile Runnable unregister;

		@GET
		public String get() {
			unregister.run();
			return "bye";
		}
	}

	/** Puts a text in front of the entity. */
	public static class Prefix implements WriterInterceptor {

		private final String text;

		public Prefix(String text) {
			this.text = text;
		}

		@Override
		public void aroundWriteTo(WriterInterceptorContext context) throws IOException {
			context.setEntity(text + context.getEntity());
			context.proceed();
		}
	}

	@Path("other")
	public static class Other {

		@GET
		public String get() {
			return "other";
		}
	}

	/** Cannot be injected, so no application can be set up with it. */
	public static class BrokenMapper implements ExceptionMapper<IllegalStateException> {

		@Context
		public void setApplication(Application application) {
			throw new IllegalStateException("boom");
		}

		@Override
		public Response toResponse(IllegalStateException exception) {
			return Response.serverError().build();
		}
	}

	/** Does not react to interrupts, like code that waits for a device. */
	@Path("stubborn")
	public static class Stubborn {

		final CountDownLatch entered = new CountDownLatch(1);
		volatile boolean release;

		@GET
		public String get() {
			entered.countDown();
			long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while (!release && System.nanoTime() < end) {
				try {
					Thread.sleep(20);
				} catch (InterruptedException e) {
					// ignored on purpose
				}
			}
			return "done";
		}
	}

	public record Token(String text) {

		public static Token valueOf(String text) {
			return new Token(text);
		}
	}

	@Path("converted")
	public static class Converted {

		@GET
		public String get(@QueryParam("token") Token token) {
			return String.valueOf(token);
		}
	}

	/** Only fails for a resource which has a parameter of the type {@link Token}. */
	public static class BrokenConverters implements ParamConverterProvider {

		@Override
		public <T> ParamConverter<T> getConverter(Class<T> rawType, Type genericType, Annotation[] annotations) {
			if (rawType == Token.class) {
				throw new IllegalStateException("no tokens");
			}
			return null;
		}
	}

	public static class EmptyApplication extends Application {
	}
}
