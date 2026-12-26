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

import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpSession;

/**
 * The part of a session which belongs to one application. The applications of a whiteboard share a
 * servlet, but not their session attributes.
 */
final class ApplicationSession implements HttpSession {

	/** A request which only gives access to the part of the application. */
	static final class Request extends HttpServletRequestWrapper {

		private final String application;

		Request(HttpServletRequest request, String application) {
			super(request);
			this.application = application;
		}

		@Override
		public HttpSession getSession() {
			return getSession(true);
		}

		@Override
		public HttpSession getSession(boolean create) {
			HttpSession session = super.getSession(create);
			return session == null ? null : new ApplicationSession(session, application);
		}
	}

	private final HttpSession session;
	private final String prefix;

	ApplicationSession(HttpSession session, String application) {
		this.session = session;
		this.prefix = "sjrws:" + application + ':';
	}

	private List<String> names() {
		return Collections.list(session.getAttributeNames()).stream().filter(n -> n.startsWith(prefix)).toList();
	}

	@Override
	public Object getAttribute(String name) {
		return session.getAttribute(prefix + name);
	}

	@Override
	public Enumeration<String> getAttributeNames() {
		return Collections.enumeration(names().stream().map(n -> n.substring(prefix.length())).toList());
	}

	@Override
	public void setAttribute(String name, Object value) {
		session.setAttribute(prefix + name, value);
	}

	@Override
	public void removeAttribute(String name) {
		session.removeAttribute(prefix + name);
	}

	/** Ends the session for all applications, as they have the same identifier. A logout must be complete. */
	@Override
	public void invalidate() {
		session.invalidate();
	}

	@Override
	public long getCreationTime() {
		return session.getCreationTime();
	}

	@Override
	public String getId() {
		return session.getId();
	}

	@Override
	public long getLastAccessedTime() {
		return session.getLastAccessedTime();
	}

	@Override
	public ServletContext getServletContext() {
		return session.getServletContext();
	}

	@Override
	public void setMaxInactiveInterval(int seconds) {
		session.setMaxInactiveInterval(seconds);
	}

	@Override
	public int getMaxInactiveInterval() {
		return session.getMaxInactiveInterval();
	}

	@Override
	public boolean isNew() {
		return session.isNew();
	}
}
