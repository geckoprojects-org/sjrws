/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client.osgi;

import java.util.concurrent.ExecutorService;

import org.eclipse.osgitech.sjrws.client.Invoker;
import org.osgi.service.jakartars.client.PromiseRxInvoker;
import org.osgi.util.promise.PromiseFactory;

import jakarta.ws.rs.client.RxInvokerProvider;
import jakarta.ws.rs.client.SyncInvoker;

/** Requests which return an OSGi Promise. */
public final class PromiseRxInvokerProvider implements RxInvokerProvider<PromiseRxInvoker> {

	@Override
	public boolean isProviderFor(Class<?> type) {
		return type == PromiseRxInvoker.class;
	}

	@Override
	public PromiseRxInvoker getRxInvoker(SyncInvoker invoker, ExecutorService executor) {
		return Invoker.create(PromiseRxInvoker.class, invoker, executor,
				(call, e) -> new PromiseFactory(e, null).submit(call::get));
	}
}
