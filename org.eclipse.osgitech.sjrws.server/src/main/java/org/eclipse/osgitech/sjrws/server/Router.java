/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import org.eclipse.osgitech.sjrws.server.transport.Exchange;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import org.eclipse.osgitech.sjrws.server.transport.RequestHandler;
import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.osgitech.sjrws.common.HeaderUtil;
import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.UriUtil;
import org.eclipse.osgitech.sjrws.server.ApplicationHandler.Result;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedMap;

/**
 * Entry point for all transports: checks a request and hands it to the application with the
 * longest matching path. The applications can be replaced at any time.
 */
public final class Router implements RequestHandler {

	private static final Logger LOG = System.getLogger(Router.class.getName());

	private final ServerOptions options;
	/** One permit for each request which may wait without a thread and for each event stream. */
	private final Semaphore suspendable;
	private final AtomicBoolean limitReported = new AtomicBoolean();
	/** {@code null} if waiting requests have no timeout. */
	private final SuspendTimer suspendTimer;
	private volatile List<ApplicationHandler> applications = List.of();

	public Router(ServerOptions options) {
		this.options = options;
		this.suspendable = new Semaphore(options.maxSuspended());
		this.suspendTimer = options.suspendTimeout() > 0 ? new SuspendTimer(options.suspendTimeout()) : null;
	}

	/** The timeout of {@link ServerOptions#suspendTimeout()} for the requests of this server, {@code null} if there is none. */
	SuspendTimer suspendTimer() {
		return suspendTimer;
	}

	/**
	 * Counts a request which is going to wait without a thread, or an event stream. They do not count as
	 * requests in process, so their number needs a limit of its own.
	 *
	 * @return false if there are too many, the request has to be rejected
	 */
	boolean suspend() {
		if (suspendable.tryAcquire()) {
			return true;
		}
		if (limitReported.compareAndSet(false, true)) {
			LOG.log(Level.WARNING, "There are " + options.maxSuspended() + " suspended requests and event streams, which is the "
					+ "limit " + ServerOptions.MAX_SUSPENDED + ". Further ones get the status 503 until one of them ends. "
					+ "Raise the limit if the clients are wanted and the memory suffices. This is reported only once");
		}
		return false;
	}

	/** The request which was counted by {@link #suspend()} is complete. */
	void resumed() {
		suspendable.release();
	}

	@Override
	public void endSuspended(long timeoutMillis) {
		applications.forEach(ApplicationHandler::endSuspended);
		if (timeoutMillis <= 0) {
			return;
		}
		int all = options.maxSuspended();
		try {
			if (suspendable.tryAcquire(all, timeoutMillis, TimeUnit.MILLISECONDS)) {
				suspendable.release(all);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	public ServerOptions options() {
		return options;
	}

	/** Replaces all applications at once. Requests which are already running are not affected. */
	public void setApplications(Collection<ApplicationHandler> handlers) {
		applications = handlers.stream()
				.sorted(Comparator.comparingInt((ApplicationHandler h) -> h.basePath().length()).reversed()).toList();
	}

	@Override
	public void handle(Exchange exchange) {
		try {
			int status = check(exchange);
			if (status != 0) {
				reject(exchange, status);
				return;
			}
			String path;
			try {
				path = UriUtil.normalizePath(exchange.rawPath());
			} catch (IllegalArgumentException e) {
				reject(exchange, 400);
				return;
			}
			Result result;
			do {
				ApplicationHandler application = find(path);
				if (application == null) {
					reject(exchange, 404);
					return;
				}
				result = application.handle(exchange, path, this);
			} while (result == Result.RETIRED);
			if (result == Result.INVALID) {
				reject(exchange, 400);
			} else if (result == Result.BUSY) {
				reject(exchange, 503);
			}
		} catch (IOException e) {
			LOG.log(Level.DEBUG, "The request was aborted", e);
			exchange.abort();
		} catch (RuntimeException e) {
			// a defect of this implementation or of a transport, which must not go unnoticed
			LOG.log(Level.ERROR, "A request failed outside of the application and its connection is terminated. "
					+ "The cause is named below", e);
			exchange.abort();
		}
	}

	private ApplicationHandler find(String path) {
		for (ApplicationHandler application : applications) {
			String base = application.basePath();
			if (path.startsWith(base) && (path.length() == base.length() || path.charAt(base.length()) == '/')) {
				return application;
			}
		}
		return null;
	}

	/** @return the status with which the request is rejected, 0 if it is accepted */
	private int check(Exchange exchange) {
		MultivaluedMap<String, String> headers = exchange.headers();
		if (!HeaderUtil.isToken(exchange.method()) || exchange.rawPath() == null || !exchange.rawPath().startsWith("/")) {
			return 400;
		}
		if ("CONNECT".equals(exchange.method())) {
			return 405;
		}
		List<String> lengths = headers.get(HttpHeaders.CONTENT_LENGTH);
		if (lengths != null) {
			// ambiguous message length allows request smuggling (CWE-444)
			if (lengths.size() != 1 || headers.containsKey("Transfer-Encoding") || !digits(lengths.get(0))) {
				return 400;
			}
			if (lengths.get(0).length() > 18 || Long.parseLong(lengths.get(0)) > options.maxEntitySize()) {
				return 413;
			}
		}
		List<String> hosts = headers.get(HttpHeaders.HOST);
		// not every web server rejects a request without the header, and it must not get around the allowed names
		if (hosts == null || hosts.size() != 1 || !validAuthority(hosts.get(0))) {
			return 400;
		}
		if (!options.allowedHosts().isEmpty()
				&& !options.allowedHosts().contains(hostName(hosts.get(0)).toLowerCase(Locale.ROOT))) {
			return 421;
		}
		return 0;
	}

	private static boolean digits(String value) {
		return !value.isEmpty() && value.chars().allMatch(c -> c >= '0' && c <= '9');
	}

	private static boolean validAuthority(String authority) {
		return !authority.isEmpty() && authority.chars().allMatch(c -> c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
				|| c >= '0' && c <= '9' || c == '.' || c == '-' || c == '_' || c == ':' || c == '[' || c == ']');
	}

	private static String hostName(String authority) {
		int colon = authority.lastIndexOf(':');
		return colon > authority.lastIndexOf(']') ? authority.substring(0, colon) : authority;
	}

	private void reject(Exchange exchange, int status) throws IOException {
		Headers<String> headers = new Headers<>();
		if (options.securityHeaders()) {
			SecurityHeaders.add(headers, exchange.secure());
		}
		if (status == 503) {
			headers.putSingle(HttpHeaders.RETRY_AFTER, "1");
		}
		if (status == 405) {
			headers.putSingle(HttpHeaders.ALLOW, "GET,HEAD,POST,PUT,PATCH,DELETE,OPTIONS");
		}
		if (status == 400) {
			// where such a request ends is not known, and what follows must not be taken for the next one (CWE-444)
			headers.putSingle("Connection", "close");
		} else {
			UnreadBody.discard(exchange, options, headers, false);
		}
		exchange.commit(status, headers, 0).close();
		exchange.close();
	}
}
