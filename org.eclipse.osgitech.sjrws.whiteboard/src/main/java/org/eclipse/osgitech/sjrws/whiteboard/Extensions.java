/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.whiteboard;

import java.util.List;

import org.eclipse.osgitech.sjrws.osgi.WhiteboardService;
import org.eclipse.osgitech.sjrws.spi.ContextValueProvider;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider;

import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.DynamicFeature;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.WriterInterceptor;

/** The types an extension can have, chapter 151.5. */
final class Extensions {

	private static final List<Class<?>> TYPES = List.of(ContainerRequestFilter.class, ContainerResponseFilter.class,
			ReaderInterceptor.class, WriterInterceptor.class, MessageBodyReader.class, MessageBodyWriter.class,
			ContextResolver.class, ExceptionMapper.class, ParamConverterProvider.class, Feature.class, DynamicFeature.class,
			ContextValueProvider.class, InjectionProvider.class);

	private Extensions() {
	}

	/** The extension types under which a service is registered. Others it implements are not used. */
	static List<Class<?>> contracts(WhiteboardService holder) {
		return TYPES.stream().filter(t -> holder.implementsType(t.getName())).toList();
	}
}
