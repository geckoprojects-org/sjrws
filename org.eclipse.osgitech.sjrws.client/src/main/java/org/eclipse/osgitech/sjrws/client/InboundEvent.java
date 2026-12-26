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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;

import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.MessageBodies;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.sse.InboundSseEvent;

/** A received event. */
record InboundEvent(TargetImpl target, String getId, String getName, String getComment, long getReconnectDelay,
		String readData) implements InboundSseEvent {

	@Override
	public boolean isReconnectDelaySet() {
		return getReconnectDelay >= 0;
	}

	@Override
	public boolean isEmpty() {
		return readData.isEmpty();
	}

	@Override
	public <T> T readData(Class<T> type) {
		return readData(type, MediaType.TEXT_PLAIN_TYPE);
	}

	@Override
	public <T> T readData(GenericType<T> type) {
		return readData(type, MediaType.TEXT_PLAIN_TYPE);
	}

	@Override
	public <T> T readData(Class<T> type, MediaType mediaType) {
		return read(type, type, mediaType);
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T readData(GenericType<T> type, MediaType mediaType) {
		return (T) read(type.getRawType(), type.getType(), mediaType);
	}

	@SuppressWarnings("unchecked")
	private <T> T read(Class<T> type, Type genericType, MediaType mediaType) {
		try {
			return target.client().<T, IOException>with(target.config(), runtime -> (T) MessageBodies.read(runtime.providers(),
					List.of(), type, genericType, ResponseImpl.NO_ANNOTATIONS, mediaType, new Headers<>(),
					new ByteArrayInputStream(readData.getBytes(StandardCharsets.UTF_8)), new HashMap<>()));
		} catch (IOException e) {
			throw new ProcessingException(e);
		}
	}
}
