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

import org.eclipse.osgitech.sjrws.client.SseSource;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.client.SseEventSourceFactory;

import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.ext.RuntimeDelegate;
import jakarta.ws.rs.sse.SseEventSource;

/** Creates event sources, chapter 151.9. */
@Component
public final class EventSourceFactory implements SseEventSourceFactory {

	/** @param delegate not used here, but the API needs it */
	@Activate
	public EventSourceFactory(@Reference RuntimeDelegate delegate) {
	}

	@Override
	public SseEventSource.Builder newBuilder(WebTarget target) {
		return new SseSource.SourceBuilder().target(target);
	}

	@Override
	public SseEventSource newSource(WebTarget target) {
		return newBuilder(target).build();
	}
}
