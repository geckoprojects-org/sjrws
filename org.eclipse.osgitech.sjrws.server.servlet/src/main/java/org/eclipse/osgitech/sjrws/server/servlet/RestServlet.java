/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server.servlet;

import java.util.function.Consumer;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.osgitech.sjrws.common.Injector;
import org.eclipse.osgitech.sjrws.server.ApplicationHandler;
import org.eclipse.osgitech.sjrws.server.Router;
import org.eclipse.osgitech.sjrws.server.transport.RequestLimiter;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;

import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRegistration;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.Application;

/**
 * Serves an application in a servlet container. It must support asynchronous processing. Without
 * OSGi the application is given by the init parameter {@code jakarta.ws.rs.Application} or to the
 * constructor, and the options of {@link ServerOptions} can be init parameters.
 */
public class RestServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final String APPLICATION = "jakarta.ws.rs.Application";

	/** Marks the dispatch whose only purpose is to abort the response. */
	static final String ABORT = RestServlet.class.getName() + ".abort";

	private transient Application application;
	private transient RequestLimiter requests;
	/** Gets the path of the context when the container has added the servlet. */
	private transient Consumer<String> contextPath;

	/** Only if the servlet was created by the container, otherwise the creator ends the requests. */
	private transient ApplicationHandler handler;
	private transient Router router;
	private transient int shutdownTimeout;

	/** The application is an init parameter. */
	public RestServlet() {
		this((Application) null);
	}

	public RestServlet(Application application) {
		this.application = application;
	}

	/** Several servlets can serve different paths with the same limits. */
	RestServlet(RequestLimiter requests, Consumer<String> contextPath) {
		this.requests = requests;
		this.contextPath = contextPath;
	}

	@Override
	public void init() throws ServletException {
		if (requests != null) {
			if (contextPath != null) {
				contextPath.accept(ApplicationHandler.normalizeBase(getServletContext().getContextPath()));
			}
			return;
		}
		if (application == null) {
			application = createApplication();
		}
		Map<String, Object> properties = new HashMap<>(application.getProperties());
		getServletConfig().getInitParameterNames().asIterator().forEachRemaining(n -> properties.put(n, getInitParameter(n)));
		router = new Router(ServerOptions.of(properties).withoutHostDefaults());
		handler = ApplicationHandler.of(application, getServletContext().getContextPath() + mapping());
		router.setApplications(List.of(handler));
		shutdownTimeout = router.options().shutdownTimeout();
		requests = new RequestLimiter(router, router.options());
	}

	/**
	 * The container only waits for requests which are in the servlet. Event streams and suspended
	 * requests would use the application after it was removed, so they are ended here. Nobody else
	 * knows the providers which were created for the application, so they are ended as well.
	 */
	@Override
	public void destroy() {
		if (handler == null) {
			return;
		}
		requests.awaitIdle(shutdownTimeout);
		handler.disconnect(true);
		// a retired handler must not get requests any more
		router.setApplications(List.of());
		// calls @PreDestroy as soon as the last request is complete
		handler.retire(() -> {
		});
		handler = null;
		router = null;
		// the container may initialize the servlet again
		requests = null;
	}

	private Application createApplication() throws ServletException {
		String name = getInitParameter(APPLICATION);
		if (name == null) {
			throw new ServletException("The init parameter " + APPLICATION + " is missing");
		}
		try {
			Class<? extends Application> type = Class.forName(name, true, getServletContext().getClassLoader())
					.asSubclass(Application.class);
			return new Injector(t -> null).create(type);
		} catch (ClassNotFoundException | RuntimeException e) {
			throw new ServletException("The application " + name + " cannot be created", e);
		}
	}

	/** The path of the first mapping. It replaces the path of the application, if there is one. */
	private String mapping() {
		ServletRegistration registration = getServletContext().getServletRegistration(getServletName());
		Collection<String> mappings = registration == null ? List.of() : registration.getMappings();
		String own = ApplicationHandler.applicationPath(application.getClass());
		for (String mapping : mappings) {
			if (mapping.endsWith("/*")) {
				String path = ApplicationHandler.normalizeBase(mapping);
				return path.endsWith(own) ? path.substring(0, path.length() - own.length()) : path;
			}
		}
		return "";
	}

	@Override
	protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
		if (request.getAttribute(ABORT) != null) {
			throw new IOException("The response is not complete");
		}
		RequestLimiter current = requests;
		if (current == null) {
			// after destroy, which a correct container does not do
			response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			return;
		}
		ServletExchange exchange = new ServletExchange(request, response);
		current.handle(exchange);
		exchange.returned();
	}

	/** Waits for running requests. */
	void awaitIdle(int seconds) {
		requests.awaitIdle(seconds);
	}
}
