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

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.gecko.sjrws.server.ApplicationHandler;
import org.gecko.sjrws.server.Router;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.gecko.sjrws.server.transport.ServerTransport.Connector;

import com.sun.net.httpserver.HttpServer;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Application;

/**
 * Started by {@link JdkLimitsTest} in a virtual machine of its own, because the server of the JDK reads
 * its limits once for the whole virtual machine. Prints what a client sees of the limits of a server.
 */
public final class JdkLimitsProbe {

	static final int REQUEST_TIMEOUT = 2;
	static final int MAX_CONNECTIONS = 2;
	static final int CONNECTIONS = 6;

	@Path("/")
	public static class Service {

		@GET
		public String get() {
			return "ok";
		}
	}

	private JdkLimitsProbe() {
	}

	/** @param args "other-server-first" if somebody else has used the server of the JDK before */
	public static void main(String[] args) throws Exception {
		report("at the start");
		if (args.length > 0 && args[0].equals("other-server-first")) {
			HttpServer.create(new InetSocketAddress("localhost", 0), 0).stop(0);
			report("after the server of somebody else");
		}
		Router router = new Router(ServerOptions.of(Map.of(ServerOptions.PORT, 0, ServerOptions.REQUEST_TIMEOUT, REQUEST_TIMEOUT,
				ServerOptions.MAX_CONNECTIONS, MAX_CONNECTIONS)));
		router.setApplications(List.of(ApplicationHandler.of(new Application() {

			@Override
			public Set<Class<?>> getClasses() {
				return Set.of(Service.class);
			}
		}, "")));
		Connector connector = ServiceLoader.load(ServerTransport.class).iterator().next().start(router, router.options());
		try {
			report("after the start of SJRWS");
			System.out.println("RESULT slowBodyEndedAfterMillis=" + slowBody(connector.port()));
			System.out.println("RESULT answeredConnections=" + connections(connector.port()));
		} finally {
			connector.stop(0);
		}
		System.out.println("RESULT complete");
		System.exit(0);
	}

	/** What the properties say, and what the server of the JDK really uses. */
	private static void report(String when) throws ReflectiveOperationException {
		System.out.println("STATE " + when + ": sun.net.httpserver.maxReqTime=" + System.getProperty("sun.net.httpserver.maxReqTime")
				+ " jdk.httpserver.maxConnections=" + System.getProperty("jdk.httpserver.maxConnections"));
		if (!when.equals("at the start")) {
			Class<?> config = Class.forName("sun.net.httpserver.ServerConfig");
			System.out.println("STATE " + when + ": ServerConfig.getMaxReqTime()=" + invoke(config, "getMaxReqTime")
					+ " ServerConfig.getMaxConnections()=" + invoke(config, "getMaxConnections"));
		}
	}

	private static Object invoke(Class<?> type, String name) throws ReflectiveOperationException {
		Method method = type.getDeclaredMethod(name);
		method.setAccessible(true);
		return method.invoke(null);
	}

	/** @return the milliseconds after which the server ended a request whose body does not come, -1 if it did not in 10 seconds */
	private static long slowBody(int port) throws IOException {
		try (Socket socket = new Socket("localhost", port)) {
			socket.setSoTimeout(10_000);
			long begin = System.nanoTime();
			socket.getOutputStream().write("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Type: text/plain\r\nContent-Length: 10\r\n\r\n"
					.getBytes(StandardCharsets.US_ASCII));
			socket.getOutputStream().flush();
			try {
				// an answer like 408 or the end of the connection
				socket.getInputStream().readAllBytes();
			} catch (SocketTimeoutException e) {
				return -1;
			} catch (SocketException e) {
				// reset
			}
			return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
		}
	}

	/** @return how many of the connections which are open at the same time got an answer */
	private static int connections(int port) throws IOException {
		List<Socket> sockets = new ArrayList<>();
		int answered = 0;
		try {
			for (int i = 0; i < CONNECTIONS; i++) {
				Socket socket = new Socket("localhost", port);
				sockets.add(socket);
				socket.setSoTimeout(1500);
				try {
					socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
					socket.getOutputStream().flush();
					InputStream in = socket.getInputStream();
					if (new String(in.readNBytes(12), StandardCharsets.US_ASCII).equals("HTTP/1.1 200")) {
						answered++;
					}
				} catch (SocketTimeoutException | SocketException e) {
					// not accepted
				}
			}
		} finally {
			for (Socket socket : sockets) {
				socket.close();
			}
		}
		return answered;
	}
}
