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

import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import jakarta.json.Json;
import jakarta.json.JsonObject;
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
		try (Client client = ClientBuilder.newClient().register(JsonBindingFeature.class)) {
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
}
