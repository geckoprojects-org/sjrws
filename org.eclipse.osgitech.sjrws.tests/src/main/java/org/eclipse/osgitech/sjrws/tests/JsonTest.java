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

import static org.eclipse.osgitech.sjrws.tests.WhiteboardFixture.RESOURCE;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.osgi.framework.BundleContext;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.MediaType;

/** A provider in a bundle of its own is used by the whiteboard and by clients, without any configuration. */
@Timeout(20)
public class JsonTest {

	@InjectBundleContext
	BundleContext context;

	@InjectService
	Client client;

	private WhiteboardFixture whiteboard;

	@Path("json")
	public static class Sum {
		@POST
		@Consumes(MediaType.APPLICATION_JSON)
		@Produces(MediaType.APPLICATION_JSON)
		public Map<String, Object> sum(List<Number> numbers) {
			return Map.of("sum", numbers.stream().mapToInt(Number::intValue).sum());
		}
	}

	@BeforeEach
	void open() throws InterruptedException {
		whiteboard = new WhiteboardFixture(context);
	}

	@AfterEach
	void close() {
		whiteboard.close();
	}

	@Test
	void serverAndClientUseTheSameExtension() {
		whiteboard.add(Sum.class, new Sum(), RESOURCE);
		Map<?, ?> result = client.target(whiteboard.endpoint()).path("json").request().post(Entity.json(List.of(1, 2, 3)), Map.class);
		assertEquals(6, ((Number) result.get("sum")).intValue());
	}
}
