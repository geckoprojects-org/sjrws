/*
 * Copyright (c) 2027 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;

/** The order of calls of a container, which a real one only produces now and then. */
class ServletExchangeTest {

	/** Only answers the named methods, every other one returns {@code null}. */
	private static <T> T fake(Class<T> type, List<String> calls, Map<String, Function<Object[], Object>> answers) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, arguments) -> {
			calls.add(method.getName());
			Function<Object[], Object> answer = answers.get(method.getName());
			return answer == null ? null : answer.apply(arguments);
		}));
	}

	/** The container completes such a request itself, and may already use its objects for another client. */
	@Test
	void nothingIsTouchedAfterAnErrorOfTheContainer() throws Exception {
		List<String> calls = new ArrayList<>();
		List<AsyncListener> listeners = new ArrayList<>();
		AsyncContext async = fake(AsyncContext.class, calls, Map.of("addListener", arguments -> {
			listeners.add((AsyncListener) arguments[0]);
			return null;
		}, "dispatch", arguments -> {
			throw new IllegalStateException("The request is complete");
		}));
		HttpServletRequest request = fake(HttpServletRequest.class, calls,
				Map.of("getHeaderNames", arguments -> Collections.emptyEnumeration(), "startAsync", arguments -> async));
		ServletExchange exchange = new ServletExchange(request, null);
		exchange.suspend();
		List<String> told = new ArrayList<>();
		exchange.onDisconnect(() -> told.add("gone"));
		calls.clear();

		listeners.get(0).onError(null);
		exchange.abort();
		exchange.close();
		listeners.get(0).onComplete(null);

		assertEquals(List.of("gone"), told);
		assertEquals(List.of(), calls);
	}
}
