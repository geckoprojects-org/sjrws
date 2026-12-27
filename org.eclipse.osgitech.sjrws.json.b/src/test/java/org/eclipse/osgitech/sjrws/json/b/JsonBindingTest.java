/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.b;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import jakarta.json.bind.JsonbException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.StreamingOutput;

class JsonBindingTest {

	public record Person(String name, List<Integer> numbers) {
	}

	@Path("json")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	public static class Resource {

		@POST
		public Person post(Person person) {
			return new Person(person.name() + "!", person.numbers().reversed());
		}

		@PUT
		public JsonObject put(JsonObject object) {
			return Json.createObjectBuilder(object).add("added", true).build();
		}
	}

	public static class App extends Application {
		@Override
		public Set<Class<?>> getClasses() {
			return Set.of(Resource.class);
		}
	}

	@Test
	void objectsAndValues() throws Exception {
		SeBootstrap.Instance server = SeBootstrap.start(App.class, SeBootstrap.Configuration.builder().port(0).build())
				.toCompletableFuture().get(5, TimeUnit.SECONDS);
		try (Client client = ClientBuilder.newClient()) {
			WebTarget target = client.target(server.configuration().baseUri()).path("json");
			assertEquals(new Person("\u20ac!", List.of(2, 1)),
					target.request().post(Entity.json(new Person("\u20ac", List.of(1, 2))), Person.class));
			assertEquals("{\"a\":1,\"added\":true}",
					target.request().put(Entity.json(Json.createObjectBuilder().add("a", 1).build()), String.class));
			assertEquals(400, target.request().post(Entity.json("{")).getStatus());
			assertEquals(400, target.request().post(Entity.json("[]")).getStatus());
			assertEquals(400, target.request().put(Entity.json("[]")).getStatus());
			assertEquals(400, target.request().put(Entity.json("{\"a\":" + "[".repeat(500_000))).getStatus());
		} finally {
			server.stop().toCompletableFuture().get(5, TimeUnit.SECONDS);
		}
	}

	@Test
	void statusOfTheStreamIsKept() throws Exception {
		SeBootstrap.Instance server = SeBootstrap.start(App.class, SeBootstrap.Configuration.builder().port(0).build())
				.toCompletableFuture().get(5, TimeUnit.SECONDS);
		// without a length, so that only reading finds out that it is larger than the default limit of 1 MiB
		StreamingOutput large = out -> {
			out.write("{\"name\":\"".getBytes(StandardCharsets.UTF_8));
			byte[] block = new byte[64 * 1024];
			Arrays.fill(block, (byte) 'x');
			for (int i = 0; i < 40; i++) {
				out.write(block);
			}
			out.write("\"}".getBytes(StandardCharsets.UTF_8));
		};
		// one client for each request: the server closes the connection of an entity which it did not read
		try (Client client = ClientBuilder.newClient()) {
			assertEquals(413, client.target(server.configuration().baseUri()).path("json").request()
					.post(Entity.entity(large, MediaType.APPLICATION_JSON)).getStatus());
		}
		try (Client client = ClientBuilder.newClient()) {
			assertEquals(413, client.target(server.configuration().baseUri()).path("json").request()
					.put(Entity.entity(large, MediaType.APPLICATION_JSON)).getStatus());
		} finally {
			server.stop().toCompletableFuture().get(5, TimeUnit.SECONDS);
		}
	}

	@Test
	void implementationIsSearchedAgainAfterAFailureAndAfterRelease() {
		AtomicBoolean installed = new AtomicBoolean();
		Implementations implementations = new Implementations(() -> {
			if (!installed.get()) {
				throw new JsonbException("JSON Binding provider not found");
			}
			return JsonbBuilder.create();
		});
		assertThrows(IllegalStateException.class, implementations::jsonb);
		installed.set(true);
		Jsonb first = implementations.jsonb();
		assertSame(first, implementations.jsonb());
		assertSame(implementations.reader(), implementations.reader());
		assertSame(implementations.writer(), implementations.writer());
		implementations.release();
		assertNotSame(first, implementations.jsonb());
	}
}
