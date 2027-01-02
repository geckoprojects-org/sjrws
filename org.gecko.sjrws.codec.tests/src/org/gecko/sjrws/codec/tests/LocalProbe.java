/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.codec.tests;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * A listener on the loopback address which records every request line it receives. A test uses it to
 * see whether the code under test opened a location named in a request body.
 */
final class LocalProbe implements AutoCloseable {

	private final ServerSocket server;
	private final List<String> requests = new CopyOnWriteArrayList<>();
	private volatile Function<Integer, String> answer = port -> null;

	LocalProbe() throws IOException {
		server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
		Thread thread = new Thread(this::accept, "local-probe");
		thread.setDaemon(true);
		thread.start();
	}

	/** Sets the body the probe answers with; without one it answers 404. */
	LocalProbe answer(Function<Integer, String> body) {
		answer = body;
		return this;
	}

	int port() {
		return server.getLocalPort();
	}

	/** The location of a path on this probe. */
	String location(String path) {
		return "http://127.0.0.1:" + port() + "/" + path;
	}

	/** The request lines received so far. */
	List<String> requests() {
		return requests;
	}

	private void accept() {
		while (!server.isClosed()) {
			try (Socket socket = server.accept()) {
				socket.setSoTimeout(2000);
				String line;
				try {
					line = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1))
							.readLine();
				} catch (IOException e) {
					line = null;
				}
				requests.add(line == null ? "<connection without request>" : line);
				String body = answer.apply(port());
				byte[] content = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
				OutputStream out = socket.getOutputStream();
				out.write(((body == null ? "HTTP/1.1 404 Not Found" : "HTTP/1.1 200 OK")
						+ "\r\nContent-Type: application/xml\r\nContent-Length: " + content.length
						+ "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
				out.write(content);
				out.flush();
			} catch (IOException e) {
				// closed, or the peer went away: the request line is recorded already
			}
		}
	}

	@Override
	public void close() throws IOException {
		server.close();
	}
}
