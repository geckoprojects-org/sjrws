/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package perf;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Paths;

import org.osgi.framework.FrameworkUtil;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;

@Path("perf")
public class Hello {
	@GET
	@Produces("text/plain")
	@Path("hello/{name}")
	public String hello(@PathParam("name") String name, @QueryParam("q") String q) {
		return "Hello " + name + ' ' + q;
	}

	@GET
	@Produces("text/plain")
	@Path("slow")
	public String slow() throws InterruptedException {
		Thread.sleep(200);
		return "slow";
	}

	@POST
	@Produces("text/plain")
	@Path("echo")
	public String echo(String body) {
		return body;
	}

	/** Starts changes of services at run time, the result appears in the statistics. */
	@GET
	@Produces("text/plain")
	@Path("churn")
	public String churn(@QueryParam("rounds") int rounds, @QueryParam("base") String base) {
		Thread thread = new Thread(new Churn(FrameworkUtil.getBundle(Hello.class).getBundleContext(), base, rounds), "churn");
		thread.setDaemon(true);
		thread.start();
		return "started";
	}

	/** Memory after a garbage collection, threads and changes of the runtime. */
	@GET
	@Produces("text/plain")
	@Path("stats")
	public String stats(@QueryParam("gc") boolean gc) throws IOException {
		if (gc) {
			System.gc();
			System.gc();
		}
		String rss = Files.readAllLines(Paths.get("/proc/self/status")).stream().filter(l -> l.startsWith("VmRSS")).findFirst()
				.orElse("").replaceAll("\\D", "");
		return "rssKB=" + rss + " heapKB=" + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1024
				+ " metaKB=" + ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed() / 1024
				+ " threads=" + ManagementFactory.getThreadMXBean().getThreadCount() + " peak="
				+ ManagementFactory.getThreadMXBean().getPeakThreadCount() + " classes="
				+ ManagementFactory.getClassLoadingMXBean().getLoadedClassCount() + " changes=" + System.getProperty("perf.changes") + " uptime="
				+ ManagementFactory.getRuntimeMXBean().getUptime() + " churn: " + System.getProperty("perf.churn");
	}
}
