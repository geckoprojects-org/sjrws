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

import java.lang.reflect.Type;

import jakarta.ws.rs.core.GenericEntity;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.SseEvent;

/** A server-sent event. */
record OutboundEvent(String getId, String getName, String getComment, long getReconnectDelay, Class<?> getType,
		Type getGenericType, MediaType getMediaType, Object getData) implements OutboundSseEvent {

	@Override
	public boolean isReconnectDelaySet() {
		return getReconnectDelay >= 0;
	}

	static final class Builder implements OutboundSseEvent.Builder {

		private String id;
		private String name;
		private String comment;
		private long reconnectDelay = SseEvent.RECONNECT_NOT_SET;
		private Class<?> type;
		private Type genericType;
		private MediaType mediaType = MediaType.TEXT_PLAIN_TYPE;
		private Object data;

		/** A line break would allow to inject other fields or events. */
		private static String line(String value) {
			if (value != null && (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0)) {
				throw new IllegalArgumentException("Line breaks are not allowed");
			}
			return value;
		}

		@Override
		public OutboundSseEvent.Builder id(String value) {
			id = line(value);
			return this;
		}

		@Override
		public OutboundSseEvent.Builder name(String value) {
			name = line(value);
			return this;
		}

		@Override
		public OutboundSseEvent.Builder reconnectDelay(long milliseconds) {
			reconnectDelay = milliseconds < 0 ? SseEvent.RECONNECT_NOT_SET : milliseconds;
			return this;
		}

		@Override
		public OutboundSseEvent.Builder mediaType(MediaType value) {
			if (value == null) {
				throw new NullPointerException("mediaType");
			}
			mediaType = value;
			return this;
		}

		@Override
		public OutboundSseEvent.Builder comment(String value) {
			comment = value;
			return this;
		}

		@Override
		@SuppressWarnings("rawtypes")
		public OutboundSseEvent.Builder data(Class dataType, Object value) {
			if (dataType == null || value == null) {
				throw new NullPointerException("type or data");
			}
			type = dataType;
			genericType = dataType;
			data = value;
			return this;
		}

		@Override
		@SuppressWarnings("rawtypes")
		public OutboundSseEvent.Builder data(GenericType dataType, Object value) {
			if (dataType == null || value == null) {
				throw new NullPointerException("type or data");
			}
			type = dataType.getRawType();
			genericType = dataType.getType();
			data = value;
			return this;
		}

		@Override
		public OutboundSseEvent.Builder data(Object value) {
			if (value instanceof GenericEntity<?> generic) {
				type = generic.getRawType();
				genericType = generic.getType();
				data = generic.getEntity();
				return this;
			}
			if (value == null) {
				throw new NullPointerException("data");
			}
			return data(value.getClass(), value);
		}

		@Override
		public OutboundSseEvent build() {
			if (comment == null && data == null) {
				throw new IllegalStateException("The event has neither data nor a comment");
			}
			return new OutboundEvent(id, name, comment, reconnectDelay, type, genericType, mediaType, data);
		}
	}
}
