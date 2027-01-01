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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Duration;

import org.osgi.framework.FrameworkUtil;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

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

	/** A large response, written in pieces. */
	@GET
	@Produces("application/octet-stream")
	@Path("large")
	public StreamingOutput large(@QueryParam("kb") int kb) {
		return out -> {
			byte[] block = new byte[8192];
			for (int left = kb * 1024; left > 0; left -= block.length) {
				out.write(block, 0, Math.min(left, block.length));
			}
		};
	}

	/** A large request, read in pieces. */
	@POST
	@Produces("text/plain")
	@Path("upload")
	public String upload(InputStream body) throws IOException {
		byte[] block = new byte[8192];
		long count = 0;
		for (int n = body.read(block); n >= 0; n = body.read(block)) {
			count += n;
		}
		return Long.toString(count);
	}

	/** An event stream which ends after some events, with a pause in milliseconds after each of them. */
	@GET
	@Produces("text/event-stream")
	@Path("events")
	public void events(@QueryParam("count") int count, @QueryParam("pause") int pause, @Context SseEventSink sink, @Context Sse sse)
			throws InterruptedException {
		try (SseEventSink events = sink) {
			for (int i = 0; i < count; i++) {
				events.send(sse.newEvent("event " + i)).toCompletableFuture().join();
				if (pause > 0) {
					Thread.sleep(pause);
				}
			}
		}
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
		String[] descriptors = new File("/proc/self/fd").list();
		return "rssKB=" + rss + " files=" + (descriptors == null ? -1 : descriptors.length) + " heapKB=" + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1024
				+ " metaKB=" + ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed() / 1024
				+ " cpuMs=" + ProcessHandle.current().info().totalCpuDuration().map(Duration::toMillis).orElse(-1L)
				+ " threads=" + ManagementFactory.getThreadMXBean().getThreadCount() + " peak="
				+ ManagementFactory.getThreadMXBean().getPeakThreadCount() + " classes="
				+ ManagementFactory.getClassLoadingMXBean().getLoadedClassCount() + " changes=" + System.getProperty("perf.changes") + " uptime="
				+ ManagementFactory.getRuntimeMXBean().getUptime() + " churn: " + System.getProperty("perf.churn");
	}
}
