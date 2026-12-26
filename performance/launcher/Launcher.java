/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Dictionary;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleException;
import org.osgi.framework.launch.Framework;
import org.osgi.framework.launch.FrameworkFactory;

/** Starts all bundles of a folder and creates a configuration: folder pid name=value... */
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
					System.out.println(e.getMessage());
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
		framework.waitForStop(0);
	}
}
