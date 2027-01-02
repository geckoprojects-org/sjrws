/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.jdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * What a server does when somebody else has used the server of the JDK before in the same virtual
 * machine, for example a Java agent for metrics. Each case needs a virtual machine of its own.
 */
@Timeout(60)
class JdkLimitsTest {

	/** @return what {@link JdkLimitsProbe} printed */
	private static String probe(String... arguments) throws Exception {
		Path output = Files.createTempFile("sjrws-limits", ".log");
		try {
			List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
					"-Xmx128m", "--add-opens", "jdk.httpserver/sun.net.httpserver=ALL-UNNAMED",
					// tells in which order the classes were initialized
					"-Xlog:class+init=info:stdout:none", "-cp", System.getProperty("java.class.path"),
					JdkLimitsProbe.class.getName()));
			command.addAll(List.of(arguments));
			Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
			try {
				assertTrue(process.waitFor(45, TimeUnit.SECONDS), "the probe did not end");
			} finally {
				process.destroyForcibly();
			}
			StringBuilder relevant = new StringBuilder();
			for (String line : Files.readAllLines(output, StandardCharsets.UTF_8)) {
				if (line.startsWith("STATE") || line.startsWith("RESULT") || line.startsWith("Exception") || line.startsWith("\tat ")
						|| line.startsWith("Caused") || line.contains("WARN") || line.contains("limits") || line.matches(".*Initializing '(sun/net/httpserver/Server(Config|Impl)|"
								+ "org/gecko/sjrws/server/jdk/JdkTransport)'.*")) {
					relevant.append(line).append(System.lineSeparator());
				}
			}
			String result = relevant.toString();
			System.out.println("JdkLimitsProbe " + String.join(" ", arguments) + ":" + System.lineSeparator() + result);
			assertTrue(result.contains("RESULT complete"), result);
			return result;
		} finally {
			Files.deleteIfExists(output);
		}
	}

	private static long value(String output, String name) {
		String start = "RESULT " + name + "=";
		int begin = output.indexOf(start) + start.length();
		return Long.parseLong(output.substring(begin, output.indexOf('\n', begin)).strip());
	}

	private static void assertBodyTimeout(String output) {
		long ended = value(output, "slowBodyEndedAfterMillis");
		assertTrue(ended >= 0 && ended < 2000L * JdkLimitsProbe.REQUEST_TIMEOUT + 2000, "a request whose body does not come is "
				+ (ended < 0 ? "not ended in 10 s" : "ended after " + ended + " ms") + " with sjrws.request.timeout="
				+ JdkLimitsProbe.REQUEST_TIMEOUT + System.lineSeparator() + output);
	}

	private static void assertLimited(String output) {
		assertBodyTimeout(output);
		assertFalse(output.contains("have no effect"), output);
		assertEquals(JdkLimitsProbe.MAX_CONNECTIONS, value(output, "answeredConnections"), "connections which were served at the "
				+ "same time with sjrws.max.connections=" + JdkLimitsProbe.MAX_CONNECTIONS + System.lineSeparator() + output);
	}

	/** The set-up: the first server of the virtual machine has its limits. */
	@Test
	void firstServerOfTheVirtualMachineHasItsLimits() throws Exception {
		assertLimited(probe());
	}

	/** The limits come too late then. The transport replaces the timeout for the body and says what is missing. */
	@Test
	void lostLimitsAfterAnotherServerOfTheJdkAreReported() throws Exception {
		String output = probe("other-server-first");
		assertBodyTimeout(output);
		assertTrue(output.contains("The limits of the HTTP server of the JDK have no effect"), output);
		assertTrue(output.contains("sun.net.httpserver.maxReqTime=2, sun.net.httpserver.idleInterval=30, "
				+ "jdk.httpserver.maxConnections=2 and sun.net.httpserver.maxReqHeaderSize=32768"), output);
		// the next server must not believe them
		assertTrue(output.contains("after the start of SJRWS: sun.net.httpserver.maxReqTime=null"), output);
	}
}
