/*
 * Copyright (c) 2027 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client.tests;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.HotSpotDiagnosticMXBean.ThreadDumpFormat;

/** Finds the threads of SJRWS. Most of them are virtual, and only a thread dump contains these. */
final class SjrwsThreads {

	private static final Pattern NAME = Pattern.compile("\"name\": \"(sjrws[^\"]*)\"");

	private SjrwsThreads() {
	}

	/** @return the names of the threads which are still running after some seconds */
	static List<String> left(String prefix) throws IOException, InterruptedException {
		List<String> left = running(prefix);
		for (int i = 0; i < 60 && !left.isEmpty(); i++) {
			Thread.sleep(50);
			left = running(prefix);
		}
		return left;
	}

	static List<String> running(String prefix) throws IOException {
		Path folder = Files.createTempDirectory("sjrws-threads");
		Path dump = folder.resolve("threads.json");
		try {
			ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).dumpThreads(dump.toString(), ThreadDumpFormat.JSON);
			return NAME.matcher(Files.readString(dump)).results().map(r -> r.group(1)).filter(n -> n.startsWith(prefix)).toList();
		} finally {
			Files.deleteIfExists(dump);
			Files.delete(folder);
		}
	}
}
