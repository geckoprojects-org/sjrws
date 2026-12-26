/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.json.nano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.MediaType;

class NanoJsonTest {

	@Path("json")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	public static class Resource {

		@GET
		public Map<String, Object> get() {
			return new TreeMap<>(Map.of("a", 1, "b", List.of(true, "\u20ac\""), "c", Map.of()));
		}

		@POST
		public JsonObject post(JsonObject object) {
			return object;
		}

		@PUT
		public int put(List<Integer> numbers) {
			return numbers.stream().mapToInt(Integer::intValue).sum();
		}

		@GET
		@Path("unknown")
		public Collection<Thread> unknown() {
			return List.of(Thread.currentThread());
		}
	}

	public static class App extends Application {
		@Override
		public Set<Class<?>> getClasses() {
			return Set.of(Resource.class);
		}
	}

	private static SeBootstrap.Instance server;
	private static Client client;
	private static WebTarget target;

	@BeforeAll
	static void start() throws Exception {
		server = SeBootstrap.start(App.class, SeBootstrap.Configuration.builder().port(0).build()).toCompletableFuture().get(5,
				TimeUnit.SECONDS);
		client = ClientBuilder.newClient().register(NanoJsonFeature.class);
		target = client.target(server.configuration().baseUri()).path("json");
	}

	@AfterAll
	static void stop() throws Exception {
		client.close();
		server.stop().toCompletableFuture().get(5, TimeUnit.SECONDS);
	}

	private static int post(String json) {
		return target.request().post(Entity.json(json)).getStatus();
	}

	@Test
	void mapsAndLists() {
		assertEquals("{\"a\":1,\"b\":[true,\"\\u20ac\\\"\"],\"c\":{}}", target.request().get(String.class));
		assertEquals("\u20ac\"", target.request().get(JsonObject.class).getArray("b").getString(1));
		assertEquals(Map.of("x", 1), target.request().post(Entity.json(Map.of("x", 1)), new GenericType<Map<String, Object>>() {
		}));
		assertEquals("6", target.request().put(Entity.json(JsonArray.from(1, 2, 3)), String.class));
	}

	@Test
	void invalidEntitiesAreTheFaultOfTheClient() {
		assertEquals(400, post("{"));
		assertEquals(400, post("{} {}"));
		assertEquals(400, post("[]"));
		assertEquals(400, post("null"));
		assertEquals(400, post(""));
	}

	@Test
	void nestingIsLimited() {
		assertEquals(200, post("{\"a\":" + "[".repeat(99) + "]".repeat(99) + "}"));
		assertEquals(400, post("{\"a\":" + "[".repeat(100) + "]".repeat(100) + "}"));
		assertEquals(400, post("{\"a\":" + "[".repeat(1_000_000)));
		assertEquals(200, post("{\"a\":\"" + "[\\\"".repeat(1000) + "\"}"));
	}

	@Test
	void otherClassesAreLeftToOthers() {
		assertEquals(500, target.path("unknown").request().get().getStatus());
	}

	@Test
	void clientReportsInvalidResponses() {
		assertThrows(ProcessingException.class, () -> target.request().get(JsonArray.class));
	}
}
