/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Dictionary;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleException;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.launch.Framework;
import org.osgi.framework.launch.FrameworkFactory;

/**
 * Starts all bundles of a folder and creates a configuration: folder pid name=value... With the property
 * perf.release=file it stops all bundles as soon as that file exists, reports what is left, and ends.
 */
public class Launcher {
	public static void main(String[] args) throws Exception {
		Map<String, String> properties = new HashMap<>();
		System.getProperties().forEach((name, value) -> properties.put(name.toString(), value.toString()));
		properties.put("org.osgi.framework.storage", System.getProperty("perf.storage", "/tmp/felix"));
		properties.put("org.osgi.framework.storage.clean", "onFirstInit");
		Framework framework = ServiceLoader.load(FrameworkFactory.class).iterator().next().newFramework(properties);
		framework.init();
		BundleContext context = framework.getBundleContext();
		File[] files = new File(args[0]).listFiles((folder, name) -> name.endsWith(".jar"));
		Arrays.sort(files);
		List<Bundle> bundles = new ArrayList<>();
		for (File file : files) {
			bundles.add(context.installBundle(file.toURI().toString()));
		}
		framework.start();
		for (Bundle bundle : bundles) {
			if (bundle.getHeaders().get("Fragment-Host") == null) {
				try {
					bundle.start();
				} catch (BundleException e) {
					// happens with Jetty 11 of Felix on Java 25, its packages can be used anyway
					System.out.println(e.getMessage() + " Cause: " + e.getCause());
				}
			}
		}
		Object admin = context.getService(context.getServiceReference("org.osgi.service.cm.ConfigurationAdmin"));
		Object configuration = admin.getClass().getMethod("getConfiguration", String.class, String.class).invoke(admin, args[1], "?");
		Dictionary<String, Object> values = new Hashtable<>();
		for (int i = 2; i < args.length; i++) {
			String[] entry = args[i].split("=", 2);
			values.put(entry[0], entry[1].matches("\\d+") ? (Object) Integer.valueOf(entry[1]) : entry[1]);
		}
		configuration.getClass().getMethod("update", Dictionary.class).invoke(configuration, values);
		String release = System.getProperty("perf.release");
		if (release == null) {
			framework.waitForStop(0);
			return;
		}
		while (!new File(release).exists()) {
			Thread.sleep(100);
		}
		release(bundles);
		framework.stop();
		framework.waitForStop(10_000);
		System.exit(0);
	}

	/** Stops the bundles in reverse order. What is still there afterwards was not given back. */
	private static void release(List<Bundle> bundles) throws Exception {
		System.out.println("released: before stop " + state());
		List<Bundle> reverse = new ArrayList<>(bundles);
		Collections.reverse(reverse);
		long start = System.nanoTime();
		String slowest = "";
		long most = 0;
		for (Bundle bundle : reverse) {
			if (bundle.getHeaders().get("Fragment-Host") == null) {
				long begin = System.nanoTime();
				bundle.stop();
				if (System.nanoTime() - begin > most) {
					most = System.nanoTime() - begin;
					slowest = bundle.getSymbolicName();
				}
			}
		}
		System.out.printf("released: all bundles stopped in %d ms, slowest %s with %d ms%n", (System.nanoTime() - start) / 1_000_000,
				slowest, most / 1_000_000);
		Thread.sleep(3000);
		System.out.println("released: after stop " + state());
		for (Thread thread : Thread.getAllStackTraces().keySet()) {
			if (thread.isAlive() && thread.getThreadGroup() != null && !"system".equals(thread.getThreadGroup().getName())) {
				System.out.println("released: thread left: " + thread.getName());
			}
		}
		for (Bundle bundle : bundles) {
			ServiceReference<?>[] used = bundle.getServicesInUse();
			if (used != null) {
				System.out.println("released: " + bundle.getSymbolicName() + " still uses " + Arrays.toString(used));
			}
		}
	}

	private static String state() throws IOException {
		System.gc();
		System.gc();
		String[] files = new File("/proc/self/fd").list();
		long sockets = 0;
		for (String file : files) {
			try {
				if (Files.readSymbolicLink(Path.of("/proc/self/fd", file)).toString().startsWith("socket:")) {
					sockets++;
				}
			} catch (IOException e) {
				// closed meanwhile
			}
		}
		return "heapKB=" + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1024 + " threads="
				+ ManagementFactory.getThreadMXBean().getThreadCount() + " files=" + files.length + " sockets=" + sockets;
	}
}
