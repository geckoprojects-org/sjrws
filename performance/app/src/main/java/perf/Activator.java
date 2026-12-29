/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package perf;

import java.util.Dictionary;
import java.util.Hashtable;

import org.osgi.annotation.bundle.Header;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;

/** Registers the resources and counts how often the runtime changes. */
@Header(name = "Bundle-Activator", value = "${@class}")
public class Activator implements BundleActivator {
	private static int changes;

	private static synchronized void changed() {
		System.setProperty("perf.changes", Integer.toString(++changes));
	}

	@Override
	public void start(BundleContext context) throws Exception {
		context.addServiceListener(e -> changed(), "(objectClass=org.osgi.service.jakartars.runtime.JakartarsServiceRuntime)");
		int count = Integer.getInteger("perf.resources", 20);
		for (int i = 0; i < count; i++) {
			Dictionary<String, Object> p = new Hashtable<>();
			p.put("osgi.jakartars.resource", true);
			Hello resource = i == 0 ? new Hello() : i % 2 == 0 ? new Even() : new Odd();
			context.registerService(Hello.class, resource, p);
		}
		if (Boolean.getBoolean("perf.inject")) {
			Injection.register(context);
		}
		System.out.println("resources registered");
	}

	@Override
	public void stop(BundleContext context) {
	}
}
