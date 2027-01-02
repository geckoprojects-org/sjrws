/*
 * Copyright (c) 2027 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.gecko.sjrws.server.transport.ServerOptions;
import org.junit.jupiter.api.Test;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;

/** What a filter changes in the request has to reach the matching and the resource method. */
class RequestContextTest {

	private static final String USER = "X-User";

	@Path("things")
	public static class Things {

		@GET
		@Path("{id}")
		public String get(@PathParam("id") String id, @Context UriInfo uriInfo) {
			return "get " + id + " " + uriInfo.getBaseUri() + " " + uriInfo.getRequestUri() + " " + uriInfo.getQueryParameters();
		}

		@PUT
		@Path("{id}")
		public String put(@PathParam("id") String id, String text) {
			return "put " + id + " " + text;
		}

		@POST
		public String post(String text) {
			return "post " + text;
		}

		@GET
		@Path("user")
		public String user(@Context SecurityContext security) {
			Principal user = security.getUserPrincipal();
			return (user == null ? "nobody" : user.getName()) + " " + security.isUserInRole("admin") + " " + security.isSecure() + " "
					+ security.getAuthenticationScheme();
		}
	}

	@PreMatching
	public static class Rewriting implements ContainerRequestFilter {

		@Override
		public void filter(ContainerRequestContext context) {
			String path = context.getUriInfo().getPath();
			if (path.endsWith("old")) {
				context.setRequestUri(URI.create("things/new?a=1"));
			} else if (path.endsWith("moved")) {
				context.setRequestUri(URI.create("https://example.org/base/"), URI.create("things/far"));
			} else if (path.endsWith("climb")) {
				context.setRequestUri(URI.create("things/x/../user"));
			}
			String method = context.getHeaderString("X-HTTP-Method-Override");
			if (method != null) {
				context.setMethod(method);
			}
		}
	}

	public static class Login implements ContainerRequestFilter {

		@Override
		public void filter(ContainerRequestContext context) {
			String name = context.getHeaderString(USER);
			if (name != null) {
				context.setSecurityContext(new SecurityContext() {

					@Override
					public Principal getUserPrincipal() {
						return () -> name;
					}

					@Override
					public boolean isUserInRole(String role) {
						return role.equals(name);
					}

					@Override
					public boolean isSecure() {
						return true;
					}

					@Override
					public String getAuthenticationScheme() {
						return "token";
					}
				});
			}
		}
	}

	public static class Replacing implements ContainerRequestFilter {

		@Override
		public void filter(ContainerRequestContext context) {
			context.setEntityStream(new ByteArrayInputStream("a longer entity".getBytes(StandardCharsets.UTF_8)));
		}
	}

	/** Both changes are only allowed before the matching. */
	public static class TooLate implements ContainerRequestFilter {

		@Override
		public void filter(ContainerRequestContext context) {
			if (context.getHeaderString("X-Method") != null) {
				context.setMethod("PUT");
			} else {
				context.setRequestUri(URI.create("things/other"));
			}
		}
	}

	private static FakeExchange handle(FakeExchange exchange, Class<?>... classes) {
		Application application = new Application() {

			@Override
			public Set<Class<?>> getClasses() {
				return Set.of(classes);
			}
		};
		Router router = new Router(ServerOptions.of(Map.of()));
		router.setApplications(List.of(ApplicationHandler.of(application, "")));
		router.handle(exchange);
		return exchange;
	}

	private static String text(FakeExchange exchange) {
		assertEquals(200, exchange.status, exchange.toString());
		return exchange.text();
	}

	@Test
	void matchingUsesTheUriOfTheFilter() {
		FakeExchange exchange = handle(new FakeExchange("GET", "/things/old?b=2"), Things.class, Rewriting.class);
		assertEquals("get new http://localhost/ http://localhost/things/new?a=1 {a=[1]}", text(exchange));
	}

	@Test
	void baseUriCanBeReplacedAsWell() {
		FakeExchange exchange = handle(new FakeExchange("GET", "/things/moved"), Things.class, Rewriting.class);
		assertEquals("get far https://example.org/base/ https://example.org/base/things/far {}", text(exchange));
	}

	@Test
	void uriOfTheFilterIsNormalized() {
		FakeExchange exchange = handle(new FakeExchange("GET", "/things/climb"), Things.class, Rewriting.class);
		assertEquals("nobody false false null", text(exchange));
	}

	@Test
	void matchingUsesTheMethodOfTheFilter() {
		FakeExchange exchange = new FakeExchange("POST", "/things/5").body("new").header("Content-Type", "text/plain")
				.header("X-HTTP-Method-Override", "PUT");
		assertEquals("put 5 new", text(handle(exchange, Things.class, Rewriting.class)));
	}

	@Test
	void resourceSeesTheSecurityContextOfTheFilter() {
		FakeExchange exchange = new FakeExchange("GET", "/things/user").header(USER, "admin");
		assertEquals("admin true true token", text(handle(exchange, Things.class, Login.class)));
		// the context belongs to the request and not to the application
		assertEquals("nobody false false null", text(handle(new FakeExchange("GET", "/things/user"), Things.class, Login.class)));
	}

	@Test
	void entityOfTheFilterIsReadCompletely() {
		FakeExchange exchange = new FakeExchange("POST", "/things").body("short").header("Content-Type", "text/plain");
		assertEquals("post a longer entity", text(handle(exchange, Things.class, Replacing.class)));
	}

	@Test
	void changesAfterTheMatchingAreRefused() {
		assertEquals(500, handle(new FakeExchange("GET", "/things/1"), Things.class, TooLate.class).status);
		assertEquals(500, handle(new FakeExchange("GET", "/things/1").header("X-Method", "1"), Things.class, TooLate.class).status);
	}
}
