/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.tck.rest;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

/**
 * Gives every process of the tests a port of its own, before a class of the TCK reads it.
 * <p>
 * The port must not be one which the system gives to outgoing connections: the server is stopped
 * and started for every test class, and in between a connection of any process could take the
 * port. So the ports are from a fixed range below those, and a locked file tells the processes
 * apart for as long as they run.
 */
public class SjrwsPorts implements LauncherSessionListener {

	private static final int FIRST_PORT = 8091;
	private static final int PORTS = 200;

	/** Holds the lock until the process ends. */
	private static FileLock lock;

	@Override
	public void launcherSessionOpened(LauncherSession session) {
		synchronized (SjrwsPorts.class) {
			if (lock != null || System.getProperty("webServerPort") != null) {
				return;
			}
			Path folder = Path.of(System.getProperty("java.io.tmpdir"), "sjrws-tck-ports");
			try {
				Files.createDirectories(folder);
				for (int port = FIRST_PORT; port < FIRST_PORT + PORTS; port++) {
					FileChannel file = FileChannel.open(folder.resolve(String.valueOf(port)), StandardOpenOption.CREATE,
							StandardOpenOption.WRITE);
					FileLock claimed = file.tryLock();
					if (claimed != null && free(port)) {
						lock = claimed;
						System.setProperty("webServerPort", String.valueOf(port));
						return;
					}
					file.close();
				}
			} catch (IOException e) {
				throw new IllegalStateException("The server of the TCK got no port, the folder " + folder + " cannot be used", e);
			}
			throw new IllegalStateException("The server of the TCK got no port: none of the " + PORTS + " ports from "
					+ FIRST_PORT + " is free");
		}
	}

	private static boolean free(int port) {
		try (ServerSocket socket = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
