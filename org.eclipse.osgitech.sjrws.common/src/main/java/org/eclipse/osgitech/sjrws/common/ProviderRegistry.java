/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

import java.lang.annotation.Annotation;
import java.lang.ref.WeakReference;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.Providers;
import jakarta.ws.rs.core.MediaType;

/** The providers of an application or a client, ordered by priority. */
public final class ProviderRegistry implements Providers {

	/** A provider with everything needed to select it, so that no reflection is needed later. */
	public record Entry<T>(T instance, Type genericType, Class<?> rawType, List<MediaType> mediaTypes, int priority,
			boolean custom) {
	}

	private record Candidate<T>(Entry<T> entry, int distance, int specificity) {
	}

	/**
	 * Identifies the order of the providers for an entity class and a media type. The class is only referenced weakly once
	 * the key is stored: the registry of a client can live longer than the bundle of an entity class.
	 */
	private static final class Key {

		private final Class<?> probe;
		private final WeakReference<Class<?>> type;
		private final String mediaType;
		private final String subtype;
		private final boolean write;
		private final int hash;

		Key(Class<?> type, MediaType mediaType, boolean write, boolean stored) {
			this.probe = stored ? null : type;
			this.type = stored ? new WeakReference<>(type) : null;
			this.mediaType = mediaType.getType();
			this.subtype = mediaType.getSubtype();
			this.write = write;
			this.hash = (type.hashCode() * 31 + hash(this.mediaType)) * 31 + hash(subtype) + (write ? 1 : 0);
		}

		/** Media types are not case-sensitive. */
		private static int hash(String text) {
			int result = 0;
			for (int i = 0; i < text.length(); i++) {
				result = result * 31 + Character.toLowerCase(text.charAt(i));
			}
			return result;
		}

		private Class<?> type() {
			return probe == null ? type.get() : probe;
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object other) {
			if (this == other) {
				return true;
			}
			Class<?> own = type();
			return other instanceof Key key && hash == key.hash && write == key.write && own != null && own == key.type()
					&& mediaType.equalsIgnoreCase(key.mediaType) && subtype.equalsIgnoreCase(key.subtype);
		}
	}

	/** The media type of a request comes from outside, so the number of remembered orders has a limit (CWE-770). */
	static final int MAX_ORDERS = 256;

	private final Config config;
	private final Injector injector;
	private final Map<Key, List<?>> orders = new ConcurrentHashMap<>();
	private final List<Entry<MessageBodyReader<?>>> readers = new ArrayList<>();
	private final List<Entry<MessageBodyWriter<?>>> writers = new ArrayList<>();
	private final List<Entry<ExceptionMapper<?>>> mappers = new ArrayList<>();
	private final List<Entry<ContextResolver<?>>> resolvers = new ArrayList<>();

	public ProviderRegistry(Config config, Injector injector) {
		this.config = config;
		this.injector = injector;
		for (Object provider : BasicProviders.all()) {
			add(provider, provider.getClass(), Integer.MAX_VALUE, Integer.MAX_VALUE, false);
		}
		for (Config.Registration registration : config.registrations()) {
			Integer reader = registration.contracts().get(MessageBodyReader.class);
			Integer writer = registration.contracts().get(MessageBodyWriter.class);
			Integer mapper = registration.contracts().get(ExceptionMapper.class);
			Integer resolver = registration.contracts().get(ContextResolver.class);
			if (reader != null || writer != null) {
				add(config.instance(registration, injector), registration.type(), reader == null ? -1 : reader,
						writer == null ? -1 : writer,
						// the lowest priority is for alternatives which must not replace the standard providers
						(reader == null ? writer : reader) != Integer.MAX_VALUE);
			}
			if (mapper != null) {
				Type type = Types.argumentOf(registration.type(), ExceptionMapper.class);
				mappers.add(new Entry<>((ExceptionMapper<?>) config.instance(registration, injector), type, Types.raw(type),
						MediaTypes.ANY, mapper, true));
			}
			if (resolver != null) {
				Type type = Types.argumentOf(registration.type(), ContextResolver.class);
				resolvers.add(new Entry<>((ContextResolver<?>) config.instance(registration, injector), type, Types.raw(type),
						Types.produces(registration.type()), resolver, true));
			}
		}
		Comparator<Entry<?>> byPriority = Comparator.comparingInt(Entry::priority);
		readers.sort(byPriority);
		writers.sort(byPriority);
		mappers.sort(byPriority);
		resolvers.sort(byPriority);
	}

	private void add(Object provider, Class<?> type, int readerPriority, int writerPriority, boolean custom) {
		if (readerPriority >= 0 && provider instanceof MessageBodyReader<?> reader) {
			Type entity = Types.argumentOf(type, MessageBodyReader.class);
			readers.add(new Entry<>(reader, entity, Types.raw(entity), Types.consumes(type), readerPriority, custom));
		}
		if (writerPriority >= 0 && provider instanceof MessageBodyWriter<?> writer) {
			Type entity = Types.argumentOf(type, MessageBodyWriter.class);
			writers.add(new Entry<>(writer, entity, Types.raw(entity), Types.produces(type), writerPriority, custom));
		}
	}

	public Injector injector() {
		return injector;
	}

	public Config config() {
		return config;
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> MessageBodyReader<T> getMessageBodyReader(Class<T> type, Type genericType, Annotation[] annotations,
			MediaType mediaType) {
		MediaType effective = mediaType == null ? MediaType.APPLICATION_OCTET_STREAM_TYPE : mediaType;
		for (Entry<MessageBodyReader<?>> entry : ordered(readers, type, effective, false)) {
			if (entry.instance().isReadable(type, genericType, annotations, effective)) {
				return (MessageBodyReader<T>) entry.instance();
			}
		}
		return null;
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> MessageBodyWriter<T> getMessageBodyWriter(Class<T> type, Type genericType, Annotation[] annotations,
			MediaType mediaType) {
		MediaType effective = mediaType == null ? MediaType.APPLICATION_OCTET_STREAM_TYPE : mediaType;
		for (Entry<MessageBodyWriter<?>> entry : ordered(writers, type, effective, true)) {
			if (entry.instance().isWriteable(type, genericType, annotations, effective)) {
				return (MessageBodyWriter<T>) entry.instance();
			}
		}
		return null;
	}

	/**
	 * The providers which can be asked for the entity, in the order of {@link #candidates}. The order only depends on the
	 * class and on the media type without its parameters, and the providers never change, so it is computed once and not for
	 * every entity.
	 */
	@SuppressWarnings("unchecked")
	private <P> List<Entry<P>> ordered(List<Entry<P>> providers, Class<?> entityType, MediaType mediaType, boolean write) {
		List<?> known = orders.get(new Key(entityType, mediaType, write, false));
		if (known == null) {
			List<Candidate<P>> candidates = candidates(providers, entityType, mediaType, write);
			List<Entry<P>> order = new ArrayList<>(candidates.size());
			for (Candidate<P> candidate : candidates) {
				order.add(candidate.entry());
			}
			known = List.copyOf(order);
			if (orders.size() >= MAX_ORDERS) {
				// rare enough, and simpler than to find out which ones are not needed any more
				orders.clear();
			}
			orders.put(new Key(entityType, mediaType, write, true), known);
		}
		return (List<Entry<P>>) known;
	}

	/** For tests. */
	int orders() {
		return orders.size();
	}

	/**
	 * Application providers first, then the nearest generic type (only for writers), then the most
	 * specific media type. The lists are already sorted by priority, and the sort is stable.
	 */
	private static <P> List<Candidate<P>> candidates(List<Entry<P>> providers, Class<?> entityType, MediaType mediaType,
			boolean write) {
		List<Candidate<P>> result = new ArrayList<>(4);
		for (Entry<P> entry : providers) {
			int specificity = MediaTypes.bestMatch(entry.mediaTypes(), mediaType);
			if (specificity < 0) {
				continue;
			}
			int distance = 0;
			Class<?> type = Types.box(entityType);
			if (!entry.rawType().isAssignableFrom(type)) {
				if (write || !type.isAssignableFrom(entry.rawType())) {
					continue;
				}
			} else if (write) {
				distance = Types.distance(type, entry.rawType());
			}
			result.add(new Candidate<>(entry, distance, specificity));
		}
		result.sort(Comparator.comparing((Candidate<P> c) -> !c.entry().custom()).thenComparingInt(Candidate::distance)
				.thenComparing(Comparator.<Candidate<P>>comparingInt(Candidate::specificity).reversed()));
		return result;
	}

	/** The types which the writers for a class can produce, for methods without {@code @Produces}. */
	public List<MediaType> producible(Class<?> type, Type genericType, Annotation[] annotations) {
		List<MediaType> result = new ArrayList<>();
		for (Entry<MessageBodyWriter<?>> entry : ordered(writers, type, MediaType.WILDCARD_TYPE, true)) {
			for (MediaType mediaType : entry.mediaTypes()) {
				if (!result.contains(mediaType) && entry.instance().isWriteable(type, genericType, annotations, mediaType)) {
					result.add(mediaType);
				}
			}
		}
		return result;
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T extends Throwable> ExceptionMapper<T> getExceptionMapper(Class<T> type) {
		Entry<ExceptionMapper<?>> best = null;
		int bestDistance = Integer.MAX_VALUE;
		for (Entry<ExceptionMapper<?>> entry : mappers) {
			if (entry.rawType().isAssignableFrom(type)) {
				int distance = Types.distance(type, entry.rawType());
				if (distance < bestDistance) {
					best = entry;
					bestDistance = distance;
				}
			}
		}
		return best == null ? null : (ExceptionMapper<T>) best.instance();
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> ContextResolver<T> getContextResolver(Class<T> type, MediaType mediaType) {
		MediaType effective = mediaType == null ? MediaType.WILDCARD_TYPE : mediaType;
		List<Candidate<ContextResolver<?>>> found = new ArrayList<>(2);
		for (Entry<ContextResolver<?>> entry : resolvers) {
			int specificity = MediaTypes.bestMatch(entry.mediaTypes(), effective);
			if (entry.rawType() == type && specificity >= 0) {
				found.add(new Candidate<>(entry, 0, specificity));
			}
		}
		if (found.isEmpty()) {
			return null;
		}
		found.sort(Comparator.<Candidate<ContextResolver<?>>>comparingInt(Candidate::specificity).reversed());
		if (found.size() == 1) {
			return (ContextResolver<T>) found.get(0).entry().instance();
		}
		return wanted -> {
			for (Candidate<ContextResolver<?>> candidate : found) {
				T context = ((ContextResolver<T>) candidate.entry().instance()).getContext(wanted);
				if (context != null) {
					return context;
				}
			}
			return null;
		};
	}
}
