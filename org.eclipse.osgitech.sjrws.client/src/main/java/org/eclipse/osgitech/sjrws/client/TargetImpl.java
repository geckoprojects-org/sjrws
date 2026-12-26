/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;

import java.net.URI;
import java.util.Map;

import org.eclipse.osgitech.sjrws.common.Config;

import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.UriBuilder;

/** A target. Only public for reflective access to its methods. */
public final class TargetImpl extends Config.Base<WebTarget> implements WebTarget {

	private final ClientImpl client;
	private final UriBuilder uri;
	private final Config config;

	TargetImpl(ClientImpl client, UriBuilder uri, Config config) {
		this.client = client;
		this.uri = uri;
		this.config = new Config(RuntimeType.CLIENT, config);
	}

	ClientImpl client() {
		return client;
	}

	@Override
	protected Config config() {
		client.checkOpen();
		return config;
	}

	@Override
	protected WebTarget self() {
		return this;
	}

	@Override
	public Configuration getConfiguration() {
		return config();
	}

	private static void notNull(String name, Object value) {
		if (name == null || value == null) {
			throw new NullPointerException("Name and value must not be null");
		}
	}

	private WebTarget with(UriBuilder builder) {
		client.checkOpen();
		return new TargetImpl(client, builder, config);
	}

	@Override
	public URI getUri() {
		client.checkOpen();
		return uri.build();
	}

	@Override
	public UriBuilder getUriBuilder() {
		client.checkOpen();
		return uri.clone();
	}

	@Override
	public WebTarget path(String path) {
		notNull(path, "");
		return with(getUriBuilder().path(path));
	}

	@Override
	public WebTarget resolveTemplate(String name, Object value) {
		notNull(name, value);
		return with(getUriBuilder().resolveTemplate(name, value));
	}

	@Override
	public WebTarget resolveTemplate(String name, Object value, boolean encodeSlashInPath) {
		notNull(name, value);
		return with(getUriBuilder().resolveTemplate(name, value, encodeSlashInPath));
	}

	@Override
	public WebTarget resolveTemplateFromEncoded(String name, Object value) {
		notNull(name, value);
		return with(getUriBuilder().resolveTemplateFromEncoded(name, value));
	}

	@Override
	public WebTarget resolveTemplates(Map<String, Object> values) {
		client.checkOpen();
		if (values.isEmpty()) {
			return this;
		}
		values.forEach(TargetImpl::notNull);
		return with(getUriBuilder().resolveTemplates(values));
	}

	@Override
	public WebTarget resolveTemplates(Map<String, Object> values, boolean encodeSlashInPath) {
		client.checkOpen();
		if (values.isEmpty()) {
			return this;
		}
		values.forEach(TargetImpl::notNull);
		return with(getUriBuilder().resolveTemplates(values, encodeSlashInPath));
	}

	@Override
	public WebTarget resolveTemplatesFromEncoded(Map<String, Object> values) {
		client.checkOpen();
		if (values.isEmpty()) {
			return this;
		}
		values.forEach(TargetImpl::notNull);
		return with(getUriBuilder().resolveTemplatesFromEncoded(values));
	}

	/**
	 * Without values, or with a single {@code null}, the parameter is removed.
	 *
	 * @throws NullPointerException if {@code null} is mixed with other values
	 */
	private static boolean remove(Object[] values) {
		if (values == null || values.length == 0 || values.length == 1 && values[0] == null) {
			return true;
		}
		for (Object value : values) {
			notNull("", value);
		}
		return false;
	}

	@Override
	public WebTarget matrixParam(String name, Object... values) {
		notNull(name, "");
		UriBuilder builder = getUriBuilder();
		return with(remove(values) ? builder.replaceMatrixParam(name, (Object[]) null) : builder.matrixParam(name, values));
	}

	@Override
	public WebTarget queryParam(String name, Object... values) {
		notNull(name, "");
		UriBuilder builder = getUriBuilder();
		return with(remove(values) ? builder.replaceQueryParam(name, (Object[]) null) : builder.queryParam(name, values));
	}

	@Override
	public Invocation.Builder request() {
		client.checkOpen();
		return new InvocationBuilder(client, config, uri.build());
	}

	@Override
	public Invocation.Builder request(String... types) {
		return request().accept(types);
	}

	@Override
	public Invocation.Builder request(MediaType... types) {
		return request().accept(types);
	}

	@Override
	public String toString() {
		return "WebTarget " + uri.toTemplate();
	}
}
