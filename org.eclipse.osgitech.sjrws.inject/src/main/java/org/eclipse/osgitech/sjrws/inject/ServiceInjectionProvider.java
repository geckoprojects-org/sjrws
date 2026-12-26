/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.inject;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Optional;

import org.eclipse.osgitech.sjrws.spi.InjectionProvider;
import org.osgi.framework.Bundle;
import org.osgi.framework.Constants;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.service.component.annotations.Component;

import jakarta.inject.Named;

/**
 * Injects OSGi services into the classes which SJRWS creates for an application. {@code @Named} can contain a
 * filter for the service, {@code Optional} allows that there is none.
 */
@Component(property = { "osgi.jakartars.extension:Boolean=true", "osgi.jakartars.name=sjrws.inject",
		"osgi.jakartars.application.select=(osgi.jakartars.name=*)", Constants.SERVICE_RANKING + ":Integer=-1000" })
public final class ServiceInjectionProvider implements InjectionProvider {

	/** The services are used by the bundle of the class, not by this one, so it gets the right type and instance. */
	@Override
	public Injection resolve(AnnotatedElement element, Class<?> owner, Class<?> type, Type genericType) {
		String place = "@Inject " + genericType.getTypeName() + " in " + owner.getName();
		Bundle bundle = FrameworkUtil.getBundle(owner);
		if (bundle == null) {
			throw new IllegalArgumentException(place + " cannot be used, because the class does not belong to a bundle");
		}
		boolean optional = type == Optional.class;
		Class<?> service = optional ? argument(genericType, place) : type;
		ServiceInjection<?> result = create(bundle, service, filter(element, place), optional, place);
		result.checkAvailable();
		return result;
	}

	private static <S> ServiceInjection<S> create(Bundle bundle, Class<S> service, String filter, boolean optional, String place) {
		return new ServiceInjection<>(bundle, service, filter, optional, place);
	}

	private static Class<?> argument(Type genericType, String place) {
		Type argument = genericType instanceof ParameterizedType p ? p.getActualTypeArguments()[0] : null;
		if (argument instanceof ParameterizedType p) {
			argument = p.getRawType();
		}
		if (argument instanceof Class<?> c) {
			return c;
		}
		throw new IllegalArgumentException(place + " does not tell the type of the service");
	}

	private static String filter(AnnotatedElement element, String place) {
		Named named = element.getAnnotation(Named.class);
		if (named == null) {
			return null;
		}
		try {
			return FrameworkUtil.createFilter(named.value()).toString();
		} catch (InvalidSyntaxException e) {
			throw new IllegalArgumentException(place + ": @Named must contain a filter like (language=de), but not " + named.value(),
					e);
		}
	}
}
