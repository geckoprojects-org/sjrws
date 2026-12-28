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

import org.eclipse.osgitech.sjrws.server.transport.Exchange;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.Config.Registration;
import org.eclipse.osgitech.sjrws.common.ContextLookup;
import org.eclipse.osgitech.sjrws.common.Injector;
import org.eclipse.osgitech.sjrws.common.Injector.Plan;
import org.eclipse.osgitech.sjrws.common.Injector.Use;
import org.eclipse.osgitech.sjrws.common.Injector.Value;
import org.eclipse.osgitech.sjrws.common.InvalidComponentException;
import org.eclipse.osgitech.sjrws.common.MediaTypes;
import org.eclipse.osgitech.sjrws.common.MessageBodies;
import org.eclipse.osgitech.sjrws.common.ProviderRegistry;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;
import org.eclipse.osgitech.sjrws.common.Types;
import org.eclipse.osgitech.sjrws.common.UriUtil;
import org.eclipse.osgitech.sjrws.common.UriUtil.Component;
import org.eclipse.osgitech.sjrws.server.ResourceMethod.Chain;
import org.eclipse.osgitech.sjrws.server.ResourceMethod.Kind;
import org.eclipse.osgitech.sjrws.spi.ContextValueProvider;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider;
import org.eclipse.osgitech.sjrws.spi.Settings;

import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Encoded;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.container.CompletionCallback;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.DynamicFeature;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.container.ResourceContext;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.GenericEntity;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.NoContentException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ext.Providers;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.WriterInterceptor;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseBroadcaster;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Processes the requests of one application. The model never changes: when something is added or
 * removed, a new handler replaces this one, which then is retired and completes its requests.
 */
public final class ApplicationHandler {

	private static final Logger LOG = System.getLogger(ApplicationHandler.class.getName());
	private static final Type PARTS = new GenericType<List<EntityPart>>() {
	}.getType();

	/** Replaces the entity of the answer to a HEAD request. */
	private static final StreamingOutput NOTHING = out -> {
	};

	/** Property with the service properties of an application in OSGi, as the whiteboard specification names it. */
	private static final String SERVICE_PROPERTIES = "osgi.jakartars.application.serviceProperties";

	/** Standard property which disables the search for features with the {@link ServiceLoader}. */
	private static final String LOAD_SERVICES = "jakarta.ws.rs.loadServices";

	/** Header with which a user can refer to an entry in the log of the server. */
	static final String ERROR_ID = "X-Error-Id";

	/** So many different origins, Accept and Content-Type headers of clients are remembered, each up to the length below. */
	private static final int MAX_REMEMBERED = 32;
	private static final int MAX_REMEMBERED_LENGTH = 128;

	/** A filter or interceptor with the criteria for its use. */
	private record Bound<T>(T instance, int priority, List<Class<? extends Annotation>> nameBindings, boolean preMatching) {
	}

	private final class Resources implements ResourceContext {

		@Override
		public <T> T getResource(Class<T> type) {
			return create(type, Parameters.request(ContextLookup.CURRENT.get()));
		}

		@Override
		public <T> T initResource(T resource) {
			injectForeign(resource, ContextLookup.CURRENT.get());
			return resource;
		}
	}

	private static final class Events implements Sse {

		@Override
		public OutboundSseEvent.Builder newEventBuilder() {
			return new OutboundEvent.Builder();
		}

		@Override
		public SseBroadcaster newBroadcaster() {
			return new Broadcaster();
		}
	}

	private final Set<ServerRequest> active = ConcurrentHashMap.newKeySet();
	private int running;
	private Runnable onIdle;
	private volatile boolean disconnected;

	/** What {@link #handle} did with a request. */
	enum Result {
		/** The response is sent or will be sent. */
		HANDLED,
		/** This handler was replaced a moment ago, so that the caller has to use the new one. */
		RETIRED,
		/** The request target is not valid, the caller has to reject the request. */
		INVALID,
		/** The application processes as many requests as it is allowed to, the caller has to reject the request. */
		BUSY
	}

	/**
	 * Property of an application: so many of its requests are processed at the same time, further ones
	 * get the status 503. Without it only the limit of the server applies, which all applications share.
	 * In OSGi it can also be a service property of the application.
	 */
	public static final String MAX_REQUESTS = "sjrws.application.max.requests";

	/** One permit for each request a thread works for, {@code null} if the application has no limit of its own. */
	private final Semaphore permits;
	private final int maxRequests;
	private final AtomicBoolean limitReported = new AtomicBoolean();

	private final String basePath;
	private final String templateBase;
	private final Application application;
	private final Config config;
	private final Injector injector;
	private final ProviderRegistry providers;
	private final Parameters parameters;
	private final List<ResourceClass> resources;
	private final List<AsyncReturnAdapter> asyncReturnAdapters;
	private final RequestMatcher matcher;
	private final ResourceContext resourceContext = new Resources();
	private final Sse sse = new Events();
	private final Map<Class<?>, ResourceClass> subResources = new ConcurrentHashMap<>();
	private final Map<Class<?>, Plan<?>> plans = new ConcurrentHashMap<>();
	private final Map<Class<?>, Plan<?>> foreignPlans = new ConcurrentHashMap<>();
	private final Map<Class<?>, ContextValueProvider<?>> contextValueProviders = new ConcurrentHashMap<>();
	/** What clients send again and again, see {@link #baseUri}, {@link #accepted} and {@link #contentType}. */
	private final Map<String, URI> baseUris = new ConcurrentHashMap<>();
	private final Map<String, List<MediaType>> accepts = new ConcurrentHashMap<>();
	private final Map<String, MediaType> contentTypes = new ConcurrentHashMap<>();
	private final List<Bound<ContainerRequestFilter>> requestFilters;
	private final List<Bound<ContainerResponseFilter>> responseFilters;
	private final List<Bound<ReaderInterceptor>> readerInterceptors;
	private final List<Bound<WriterInterceptor>> writerInterceptors;
	private final List<DynamicFeature> dynamicFeatures;
	private final Set<Class<? extends Annotation>> applicationBindings;
	private final List<ContainerRequestFilter> preMatchingFilters;
	private final Chain globalChain;

	/**
	 * @param basePath            encoded path of the application without trailing slash, "" for the root
	 * @param config              registered components, the features are applied here
	 * @param resources           root resource classes
	 * @param asyncReturnAdapters additional asynchronous return types
	 */
	public ApplicationHandler(String basePath, Application application, Config config, Collection<ResourceClass> resources,
			List<AsyncReturnAdapter> asyncReturnAdapters) {
		this(basePath, basePath, application, config, resources, asyncReturnAdapters);
	}

	/**
	 * @param basePath            encoded path of the application without trailing slash, "" for the root
	 * @param templateBase        the part of the base path which belongs to the application itself and not to
	 *                            the server, it starts {@code UriInfo.getMatchedResourceTemplate()}
	 * @param config              registered components, the features are applied here
	 * @param resources           root resource classes
	 * @param asyncReturnAdapters additional asynchronous return types
	 */
	@SuppressWarnings("rawtypes")
	public ApplicationHandler(String basePath, String templateBase, Application application, Config config,
			Collection<ResourceClass> resources, List<AsyncReturnAdapter> asyncReturnAdapters) {
		this.basePath = basePath;
		this.templateBase = templateBase;
		this.application = application;
		this.config = config;
		this.resources = List.copyOf(resources);
		this.asyncReturnAdapters = Stream.concat(Stream.of(AsyncReturnAdapter.COMPLETION_STAGE), asyncReturnAdapters.stream())
				.toList();
		maxRequests = maxRequests(config);
		permits = maxRequests > 0 ? new Semaphore(maxRequests) : null;
		injector = new Injector(this::lookup, injectionProvider(config), true);
		injector.inject(application);
		config.configureFeatures(injector);
		providers = new ProviderRegistry(config, injector);
		applicationBindings = Set.copyOf(ResourceClass.hierarchyBindings(application.getClass()));
		requestFilters = bound(config, ContainerRequestFilter.class, false);
		responseFilters = bound(config, ContainerResponseFilter.class, true);
		readerInterceptors = bound(config, ReaderInterceptor.class, false);
		writerInterceptors = bound(config, WriterInterceptor.class, false);
		dynamicFeatures = bound(config, DynamicFeature.class, false).stream().map(Bound::instance).toList();
		for (Bound<ContextValueProvider> provider : bound(config, ContextValueProvider.class, false)) {
			contextValueProviders.putIfAbsent(provider.instance().type(), provider.instance());
		}
		preMatchingFilters = requestFilters.stream().filter(Bound::preMatching).map(Bound::instance).toList();
		globalChain = chain(List.of(), requestFilters, responseFilters, readerInterceptors, writerInterceptors);
		parameters = new Parameters(bound(config, ParamConverterProvider.class, false).stream().map(Bound::instance).toList(),
				injector);
		for (ResourceClass resource : this.resources) {
			try {
				prepare(resource);
			} catch (IllegalArgumentException e) {
				throw new InvalidComponentException(resource, e);
			}
		}
		matcher = new RequestMatcher(this, this.resources);
	}

	/**
	 * @return 0 if the application has no limit of its own
	 * @throws IllegalArgumentException if the value is not a number of at least 1: a typing error must not remove the limit
	 */
	private static int maxRequests(Config config) {
		Object value = config.getProperty(MAX_REQUESTS);
		if (value == null && config.getProperty(SERVICE_PROPERTIES) instanceof Map<?, ?> service) {
			value = service.get(MAX_REQUESTS);
		}
		return value == null ? 0 : (int) new Settings(Map.of(MAX_REQUESTS, value), "").number(MAX_REQUESTS, 0, 1, Integer.MAX_VALUE);
	}

	/** Must be known before anything is created. */
	private static InjectionProvider injectionProvider(Config config) {
		for (Registration registration : config.registrations()) {
			if (registration.contracts().containsKey(InjectionProvider.class)) {
				return InjectionProvider.class.cast(config.instance(registration, new Injector(t -> null)));
			}
		}
		return null;
	}

	/** Creates the handler for the classes and singletons of an application. */
	public static ApplicationHandler of(Application application, String contextPath) {
		Config config = new Config(RuntimeType.SERVER);
		application.getProperties().forEach(config::setProperty);
		List<ResourceClass> resources = new ArrayList<>();
		addComponents(application, config, resources);
		if (!"false".equals(String.valueOf(application.getProperties().get(LOAD_SERVICES)))) {
			for (Class<?> type : List.of(Feature.class, DynamicFeature.class)) {
				for (Object service : ServiceLoader.load(type)) {
					new Config.Context(config).register(service);
				}
			}
		}
		String applicationPath = applicationPath(application.getClass());
		return new ApplicationHandler(contextPath + applicationPath, applicationPath, application, config, resources, List.of());
	}

	/** Adds the classes and singletons of an application to its configuration and resources. */
	@SuppressWarnings("deprecation")
	public static void addComponents(Application application, Config config, List<ResourceClass> resources) {
		Config.Context context = new Config.Context(config);
		Set<Class<?>> singletons = new HashSet<>();
		for (Object singleton : application.getSingletons()) {
			singletons.add(singleton.getClass());
			boolean root = ResourceClass.isRoot(singleton.getClass());
			if (root) {
				resources.add(ResourceClass.of(singleton.getClass(), InstanceProvider.singleton(singleton)));
			}
			if (Config.isProvider(singleton.getClass()) || !root) {
				context.register(singleton);
			}
		}
		for (Class<?> type : application.getClasses()) {
			if (singletons.contains(type)) {
				continue;
			}
			boolean root = ResourceClass.isRoot(type);
			if (root) {
				resources.add(ResourceClass.of(type, null));
			}
			if (Config.isProvider(type) || !root) {
				context.register(type);
			}
		}
	}

	/** The normalized value of {@link ApplicationPath}, "" if there is none. */
	public static String applicationPath(Class<? extends Application> application) {
		ApplicationPath path = Types.annotation(application, ApplicationPath.class);
		return path == null ? "" : normalizeBase(path.value());
	}

	/** Encodes a base path, adds the leading slash and removes the trailing one. */
	public static String normalizeBase(String path) {
		String result = path.trim();
		if (result.endsWith("/*")) {
			result = result.substring(0, result.length() - 2);
		}
		while (result.endsWith("/")) {
			result = result.substring(0, result.length() - 1);
		}
		while (result.startsWith("/")) {
			result = result.substring(1);
		}
		return result.isEmpty() ? "" : '/' + UriUtil.canonicalLiteral(UriUtil.encode(result, Component.PATH, true, false));
	}

	private <T> List<Bound<T>> bound(Config source, Class<T> contract, boolean descending) {
		List<Bound<T>> result = new ArrayList<>();
		for (Config.Registration registration : source.registrations()) {
			Integer priority = registration.contracts().get(contract);
			if (priority != null) {
				result.add(new Bound<>(contract.cast(source.instance(registration, injector)), priority,
						Types.nameBindings(registration.type().getAnnotations()),
						registration.type().isAnnotationPresent(PreMatching.class)));
			}
		}
		Comparator<Bound<T>> order = Comparator.comparingInt(Bound::priority);
		result.sort(descending ? order.reversed() : order);
		return result;
	}

	private <T> List<T> select(List<Bound<T>> all, Collection<Class<? extends Annotation>> bindings) {
		List<T> result = new ArrayList<>(all.size());
		for (Bound<T> bound : all) {
			if (!bound.preMatching() && bound.nameBindings().stream().allMatch(b -> bindings.contains(b) || applicationBindings.contains(b))) {
				result.add(bound.instance());
			}
		}
		return List.copyOf(result);
	}

	private Chain chain(Collection<Class<? extends Annotation>> bindings, List<Bound<ContainerRequestFilter>> request,
			List<Bound<ContainerResponseFilter>> response, List<Bound<ReaderInterceptor>> reader,
			List<Bound<WriterInterceptor>> writer) {
		// pre-matching only applies to request filters, a class can implement both
		List<Bound<ContainerResponseFilter>> responses = response.stream()
				.map(b -> new Bound<>(b.instance(), b.priority(), b.nameBindings(), false)).toList();
		return new Chain(select(request, bindings), select(responses, bindings), select(reader, bindings), select(writer, bindings));
	}

	private Chain chain(ResourceMethod method) {
		if (dynamicFeatures.isEmpty()) {
			return method.nameBindings().isEmpty() ? globalChain
					: chain(method.nameBindings(), requestFilters, responseFilters, readerInterceptors, writerInterceptors);
		}
		Config dynamic = new Config(RuntimeType.SERVER);
		config.getProperties().forEach(dynamic::setProperty);
		ResourceInfo info = new ResourceInfo() {

			@Override
			public Method getResourceMethod() {
				return method.method();
			}

			@Override
			public Class<?> getResourceClass() {
				return method.resourceClass();
			}
		};
		dynamicFeatures.forEach(f -> f.configure(info, new Config.Context(dynamic)));
		if (dynamic.registrations().isEmpty() && method.nameBindings().isEmpty()) {
			return globalChain;
		}
		return chain(method.nameBindings(), merge(requestFilters, dynamic, ContainerRequestFilter.class, false),
				merge(responseFilters, dynamic, ContainerResponseFilter.class, true),
				merge(readerInterceptors, dynamic, ReaderInterceptor.class, false),
				merge(writerInterceptors, dynamic, WriterInterceptor.class, false));
	}

	private <T> List<Bound<T>> merge(List<Bound<T>> global, Config dynamic, Class<T> contract, boolean descending) {
		List<Bound<T>> result = new ArrayList<>(global);
		for (Bound<T> bound : bound(dynamic, contract, false)) {
			// explicitly registered for the method, so its own name bindings do not matter
			result.add(new Bound<>(bound.instance(), bound.priority(), List.of(), false));
		}
		Comparator<Bound<T>> order = Comparator.comparingInt(Bound::priority);
		result.sort(descending ? order.reversed() : order);
		return result;
	}

	private void prepare(ResourceClass resource) {
		if (resource.instances() == null && resource.pattern() != null && !plan(resource.type()).creatable()) {
			throw new IllegalArgumentException(resource.type().getName() + " has no suitable constructor");
		}
		boolean encoded = resource.type().isAnnotationPresent(Encoded.class);
		Stream.concat(resource.resourceMethods().stream(), resource.subResourceMethods().stream())
				.forEach(m -> prepare(m, encoded));
	}

	private void prepare(ResourceMethod model, boolean classEncoded) {
		Method method = model.method();
		method.setAccessible(true);
		Method annotated = ResourceClass.annotated(method, model.resourceClass());
		boolean encoded = classEncoded || annotated.isAnnotationPresent(Encoded.class);
		Parameter[] declared = annotated.getParameters();
		Class<?>[] types = method.getParameterTypes();
		Type[] genericTypes = method.getGenericParameterTypes();
		Value[] arguments = new Value[types.length];
		boolean entity = false;
		for (int i = 0; i < types.length; i++) {
			Annotation[] annotations = declared[i].getAnnotations();
			Type genericType = Types.resolve(genericTypes[i], model.resourceClass());
			Class<?> type = genericTypes[i] instanceof TypeVariable<?> ? Types.raw(genericType) : types[i];
			if (declared[i].isAnnotationPresent(Suspended.class)) {
				model.kind = Kind.SUSPENDED;
				arguments[i] = request -> Parameters.request(request).asyncResponse;
			} else if (declared[i].isAnnotationPresent(Context.class)) {
				if (type == SseEventSink.class) {
					model.kind = Kind.EVENT_STREAM;
					arguments[i] = request -> Parameters.request(request).eventSink;
				} else {
					arguments[i] = injector.contextValue(type, genericType);
				}
			} else {
				arguments[i] = parameters.resolve(declared[i], type, genericType, annotations, encoded);
				if (arguments[i] == null) {
					if (entity) {
						throw new IllegalArgumentException(method + " has more than one entity parameter");
					}
					entity = true;
					arguments[i] = request -> readEntity(Parameters.request(request), type, genericType, annotations);
				}
			}
		}
		model.arguments = arguments;
		Type returnType = Types.resolve(method.getGenericReturnType(), model.resourceClass());
		for (AsyncReturnAdapter adapter : asyncReturnAdapters) {
			if (model.httpMethod() != null && adapter.supports(method.getReturnType())) {
				model.asyncReturn = adapter;
				returnType = Types.argument(returnType);
			}
		}
		model.entityType = returnType;
		model.chain = model.httpMethod() == null ? globalChain : chain(model);
	}

	public String basePath() {
		return basePath;
	}

	/**
	 * The base URI for requests to an origin, parsed once and not for every request.
	 *
	 * @param origin scheme and authority, the authority is the Host header of a client
	 * @throws IllegalArgumentException if the origin is not valid
	 */
	URI baseUri(String origin) {
		URI base = baseUris.get(origin);
		if (base == null) {
			base = URI.create(origin + basePath + '/');
			remember(baseUris, origin, base);
		}
		return base;
	}

	/** For tests: the number of texts of clients which are remembered. */
	int remembered() {
		return baseUris.size() + accepts.size() + contentTypes.size();
	}

	/** The texts come from clients, so only a few short ones are remembered (CWE-770). */
	private static <T> void remember(Map<String, T> known, String text, T parsed) {
		if (text.length() > MAX_REMEMBERED_LENGTH) {
			return;
		}
		if (known.size() >= MAX_REMEMBERED) {
			// rare enough, and simpler than to find out which ones are not needed any more
			known.clear();
		}
		known.put(text, parsed);
	}

	/**
	 * The media types of an Accept header, most preferred first. Clients send few different ones, so they are
	 * parsed and sorted once.
	 *
	 * @throws IllegalArgumentException if the header is not valid
	 */
	List<MediaType> accepted(String header) {
		List<MediaType> types = accepts.get(header);
		if (types == null) {
			List<MediaType> parsed = MediaTypes.parseAccept(header);
			types = parsed == MediaTypes.ANY ? parsed : Collections.unmodifiableList(parsed);
			if (types.size() <= ServerRequest.MAX_ACCEPT) {
				remember(accepts, header, types);
			}
		}
		return types;
	}

	/**
	 * The media type of a Content-Type header.
	 *
	 * @throws IllegalArgumentException if the header is not valid
	 */
	MediaType contentType(String header) {
		MediaType type = contentTypes.get(header);
		if (type == null) {
			type = MediaTypes.parse(header);
			remember(contentTypes, header, type);
		}
		return type;
	}

	public Application application() {
		return application;
	}

	public Config config() {
		return config;
	}

	public List<ResourceClass> resources() {
		return resources;
	}

	Injector injector() {
		return injector;
	}

	ProviderRegistry providers() {
		return providers;
	}

	Chain globalChain() {
		return globalChain;
	}

	ContextValueProvider<?> contextValueProvider(Class<?> type) {
		return contextValueProviders.get(type);
	}

	/** Context values which do not depend on a request. */
	Object lookup(Class<?> type) {
		if (type == Providers.class) {
			return providers;
		} else if (type == Configuration.class) {
			return config;
		} else if (type == ResourceContext.class) {
			return resourceContext;
		} else if (type == Sse.class) {
			return sse;
		} else if (type == Application.class || type == application.getClass()) {
			return application;
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private <T> Plan<T> plan(Class<T> type) {
		return (Plan<T>) plans.computeIfAbsent(type,
				t -> injector.plan(t, parameters.resolver(t.isAnnotationPresent(Encoded.class)), Use.REQUEST));
	}

	/** Creates an instance which lives as long as the request. */
	<T> T create(Class<T> type, ServerRequest request) {
		Plan<T> plan = plan(type);
		T instance = plan.create(request);
		if (plan.hasPreDestroy()) {
			request.onRelease(() -> plan.destroy(instance));
		}
		return instance;
	}

	ResourceClass subResource(Class<?> type) {
		return subResources.computeIfAbsent(type, t -> {
			ResourceClass resource = ResourceClass.of(t, null);
			prepare(resource);
			return resource;
		});
	}

	/** For instances which are used by one request, but were created by somebody else. */
	@SuppressWarnings("unchecked")
	private <T> void injectForeign(T instance, ContextLookup request) {
		Plan<T> plan = (Plan<T>) foreignPlans.computeIfAbsent(instance.getClass(),
				t -> injector.plan(t, parameters.resolver(t.isAnnotationPresent(Encoded.class)), Use.FOREIGN));
		plan.inject(instance, request);
	}

	/** The instance which handles the request, released together with it. */
	Object instance(ServerRequest request, ResourceClass resource) {
		InstanceProvider instances = resource.instances();
		if (instances == null) {
			return create(resource.type(), request);
		}
		Object instance = instances.get();
		if (instance == null) {
			// the service was unregistered a moment ago
			throw new NotFoundException();
		}
		request.instances = instances;
		request.onRelease(() -> instances.release(instance));
		if (!instances.isShared()) {
			injectForeign(instance, request);
		} else if (resource.injected != instance) {
			// the first requests can arrive at the same time, and nobody may see a half injected instance
			synchronized (resource) {
				if (resource.injected != instance) {
					injector.inject(instance);
					resource.injected = instance;
				}
			}
		}
		return instance;
	}

	Object locate(ServerRequest request, ResourceMethod locator, Object instance) {
		Object result = invoke(request, locator, instance);
		return result instanceof Class<?> type ? create(type, request) : result;
	}

	private static Object invoke(ServerRequest request, ResourceMethod method, Object instance) {
		Object[] arguments = new Object[method.arguments.length];
		for (int i = 0; i < arguments.length; i++) {
			arguments[i] = method.arguments[i].get(request);
		}
		try {
			return method.method().invoke(instance, arguments);
		} catch (InvocationTargetException e) {
			throw sneaky(e.getCause());
		} catch (IllegalAccessException e) {
			// not a WebApplicationException, so that it is logged with an error id
			throw new IllegalStateException("The resource method cannot be called", e);
		}
	}

	/** Checked exceptions of the application must reach the exception mappers as they are. */
	@SuppressWarnings("unchecked")
	private static <T extends Throwable> RuntimeException sneaky(Throwable failure) throws T {
		throw (T) failure;
	}

	private Object readEntity(ServerRequest request, Class<?> type, Type genericType, Annotation[] annotations) {
		MediaType mediaType = request.getMediaType();
		boolean empty = !request.hasEntity();
		if (mediaType == null) {
			mediaType = MediaType.APPLICATION_OCTET_STREAM_TYPE;
			if (empty && providers.getMessageBodyReader(type, genericType, annotations, mediaType) == null) {
				return null;
			}
		}
		try {
			return MessageBodies.read(providers, request.chain().readerInterceptors(), type, genericType, annotations, mediaType,
					request.getHeaders(), request.getEntityStream(), request.properties, request::onRelease);
		} catch (NoContentException e) {
			throw new BadRequestException("The entity is empty", e);
		} catch (IOException e) {
			throw sneaky(e);
		}
	}

	@SuppressWarnings("unchecked")
	List<EntityPart> readParts(ServerRequest request) {
		return (List<EntityPart>) readEntity(request, List.class, PARTS, ResponseImpl.NO_ANNOTATIONS);
	}

	private synchronized boolean enter() {
		if (onIdle != null) {
			return false;
		}
		running++;
		return true;
	}

	private void leave() {
		Runnable idle;
		synchronized (this) {
			idle = --running == 0 ? onIdle : null;
		}
		if (idle != null) {
			try {
				idle.run();
			} catch (RuntimeException e) {
				// the request which happened to be the last one is not the cause
				LOG.log(Level.ERROR, "The retired application could not be cleaned up, so something it used may stay "
						+ "in use. The cause is named below", e);
			}
		}
	}

	/**
	 * Accepts no more requests. Those which are running can complete.
	 *
	 * @param idle called once when no request is running any more
	 */
	public void retire(Runnable idle) {
		Runnable end = () -> {
			try {
				// the providers and singletons which this handler created from classes
				injector.destroy();
			} finally {
				idle.run();
			}
		};
		synchronized (this) {
			if (onIdle != null) {
				throw new IllegalStateException("The application is already retired");
			}
			onIdle = end;
			if (running > 0) {
				return;
			}
		}
		end.run();
	}

	/**
	 * Ends all event streams and suspended requests which use a component that is gone, because
	 * they could otherwise keep it in use for ever.
	 *
	 * @param all whether to end all requests, otherwise only those whose {@link InstanceProvider} is gone
	 */
	public void disconnect(boolean all) {
		disconnected |= all;
		for (ServerRequest request : active) {
			if (gone(request)) {
				// a slow client must not block the caller
				Thread.startVirtualThread(() -> disconnect(request));
			}
		}
	}

	private boolean gone(ServerRequest request) {
		InstanceProvider instances = request.instances;
		return disconnected || instances != null && instances.gone();
	}

	private void disconnect(ServerRequest request) {
		request.ended = true;
		if (request.eventSink != null) {
			request.eventSink.close();
		} else if (request.asyncResponse != null) {
			request.asyncResponse.cancel();
		} else if (request.awaiting) {
			complete(request, Response.status(Status.SERVICE_UNAVAILABLE).build(), null);
		}
	}

	/**
	 * Ends the event streams and the requests which wait for their response without a thread, because
	 * their server stops. Unlike {@link #disconnect} it does not affect later requests.
	 */
	void endSuspended() {
		for (ServerRequest request : active) {
			// a slow client must not block the caller
			Thread.startVirtualThread(() -> disconnect(request));
		}
	}

	Result handle(Exchange exchange, String path, Router server) {
		if (!enter()) {
			return Result.RETIRED;
		}
		if (permits != null && !permits.tryAcquire()) {
			// no waiting: the thread would keep a place of the server, which the other applications need
			leave();
			reportLimit();
			return Result.BUSY;
		}
		try {
			ServerRequest request;
			try {
				request = new ServerRequest(this, exchange, path, server.options());
				request.server = server;
			} catch (BadRequestException e) {
				// rejected by the caller like every other request which is not valid
				leave();
				return Result.INVALID;
			} catch (RuntimeException e) {
				leave();
				throw e;
			}
			active.add(request);
			try {
				ScopedValue.where(ContextLookup.CURRENT, request).run(() -> process(request));
			} finally {
				finished(request);
			}
			return Result.HANDLED;
		} finally {
			// like the limit of the server: a request which waits without a thread does not count
			if (permits != null) {
				permits.release();
			}
		}
	}

	private void reportLimit() {
		if (limitReported.compareAndSet(false, true)) {
			LOG.log(Level.WARNING, "The application at \"" + (basePath.isEmpty() ? "/" : basePath) + "\" processes " + maxRequests
					+ " requests at the same time, which is its limit " + MAX_REQUESTS + ". Further ones get the status 503 "
					+ "with Retry-After until one of them ends. Raise the limit if the load is wanted, or look for requests "
					+ "which take too long. This is reported only once");
		}
	}

	/** A request ends when the response is complete and the resource method has returned, in any order. */
	private void finished(ServerRequest request) {
		if (request.parts.decrementAndGet() == 0) {
			active.remove(request);
			try {
				request.release();
			} finally {
				leave();
			}
		}
	}

	private void process(ServerRequest request) {
		try {
			if (!filter(request, preMatchingFilters)) {
				return;
			}
			request.phase = ServerRequest.Phase.MATCHING;
			Response options = matcher.match(request);
			request.uriInfo().prependTemplate(templateBase);
			request.phase = ServerRequest.Phase.MATCHED;
			ResourceMethod method = request.resourceMethod;
			if (!filter(request, request.chain().requestFilters())) {
				return;
			}
			if (options != null) {
				complete(request, options, null);
				return;
			}
			boolean suspended = method.kind == Kind.SUSPENDED || method.kind == Kind.EVENT_STREAM;
			if ((suspended || method.asyncReturn != null) && !countSuspended(request)) {
				return;
			}
			if (method.kind == Kind.SUSPENDED) {
				request.asyncResponse = new AsyncResponseImpl(request, request.options.suspendTimeout());
			} else if (method.kind == Kind.EVENT_STREAM) {
				request.eventSink = new EventSink(request);
			}
			if (suspended) {
				// before the method, because the response can be complete before it returns
				request.exchange.suspend();
				boolean noticed = watch(request);
				if (!noticed && request.eventSink != null) {
					request.eventSink.probe(request.options.idleTimeout());
				}
			}
			Object result = invoke(request, method, request.resource);
			if (method.kind == Kind.SUSPENDED) {
				// answered by the application
			} else if (method.kind == Kind.EVENT_STREAM) {
				request.eventSink.start();
			} else if (method.asyncReturn != null && result != null) {
				await(request, method.asyncReturn.toCompletionStage(result));
			} else {
				complete(request, result, null);
			}
			if (gone(request)) {
				// it was unregistered before the request was suspended
				disconnect(request);
			}
		} catch (Throwable e) {
			boolean reported = request.asyncResponse != null ? request.asyncResponse.resume(e) : complete(request, null, e);
			if (!reported) {
				// the client already has its response, so the log is the only place where this can be seen
				LOG.log(Level.WARNING, "The method " + (request.resourceMethod == null ? "of a request" : request.resourceMethod.method())
						+ " failed after its response was sent. The client does not learn about it. The cause is named below", e);
			}
			if (request.asyncResponse == null && request.eventSink != null) {
				request.eventSink.close();
			}
		}
	}

	/**
	 * A request which can outlast its thread needs one of the places for them.
	 *
	 * @return false if there is none, the request is answered
	 */
	private boolean countSuspended(ServerRequest request) {
		Router server = request.server;
		if (server.suspend()) {
			request.onRelease(server::resumed);
			return true;
		}
		complete(request, Response.status(Status.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, 1).build(), null);
		return false;
	}

	/** @return whether the transport tells if the client is gone */
	private boolean watch(ServerRequest request) {
		return request.exchange.onDisconnect(() -> Thread.startVirtualThread(() -> clientGone(request)));
	}

	/** Nobody waits for the response any more, so the request must not keep anything. */
	private void clientGone(ServerRequest request) {
		if (request.eventSink != null) {
			request.eventSink.disconnected();
			return;
		}
		if (!request.responded.compareAndSet(false, true)) {
			// the response is being sent, which fails by itself
			return;
		}
		if (request.asyncResponse != null) {
			request.asyncResponse.clientGone();
		}
		// the callbacks may use what was injected with @Context
		ScopedValue.where(ContextLookup.CURRENT, request)
				.run(() -> release(request, new IOException("The client closed the connection"), true));
	}

	private void await(ServerRequest request, CompletionStage<?> stage) {
		SuspendTimer timer = request.server.suspendTimer();
		SuspendTimer.Entry timeout = null;
		if (!done(stage)) {
			request.exchange.suspend();
			request.awaiting = true;
			watch(request);
			if (timer != null) {
				int seconds = request.options.suspendTimeout();
				timeout = timer.add(() -> overdue(request, seconds));
			}
		}
		SuspendTimer.Entry pending = timeout;
		stage.whenComplete((value, failure) -> {
			if (pending != null) {
				timer.cancel(pending);
			}
			complete(request, value,
					failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
		});
	}

	/** The result of an asynchronous method did not arrive in time. */
	private void overdue(ServerRequest request, int seconds) {
		if (!request.responded.get()) {
			// before the response, whose client may act on it at once
			LOG.log(Level.WARNING, suspendedTooLong(request, seconds) + " Complete every result which the method returns, "
					+ "or change " + ServerOptions.SUSPEND_TIMEOUT);
			complete(request, Response.status(Status.SERVICE_UNAVAILABLE).build(), null);
		}
	}

	static String suspendedTooLong(ServerRequest request, int seconds) {
		return "A request to " + request.resourceMethod.method() + " got no response within " + seconds
				+ " seconds and is answered with the status 503.";
	}

	private static boolean done(CompletionStage<?> stage) {
		try {
			return stage.toCompletableFuture().isDone();
		} catch (UnsupportedOperationException e) {
			// an own implementation need not support this, then the result is simply awaited
			return false;
		}
	}

	/** @return false if a filter aborted the request */
	private boolean filter(ServerRequest request, List<ContainerRequestFilter> filters) throws IOException {
		for (ContainerRequestFilter filter : filters) {
			filter.filter(request);
			if (request.abortResponse != null) {
				complete(request, request.abortResponse, null);
				return false;
			}
		}
		return true;
	}

	/**
	 * Sends the response, exactly once for a request. Can be called by any thread.
	 *
	 * @return false if the response was already sent, so that the result or failure is dropped
	 */
	boolean complete(ServerRequest request, Object result, Throwable failure) {
		if (!request.responded.compareAndSet(false, true)) {
			if (failure != null) {
				LOG.log(Level.DEBUG, "Failure after the response was sent", failure);
			}
			return false;
		}
		ScopedValue.where(ContextLookup.CURRENT, request).run(() -> respond(request, result, failure));
		return true;
	}

	private void respond(ServerRequest request, Object result, Throwable failure) {
		Throwable unmapped = null;
		boolean disconnected = false;
		try {
			ResponseImpl response;
			if (failure == null) {
				response = response(request, result);
			} else {
				response = mapped(request, failure);
				unmapped = response == null ? failure : null;
			}
			if (response == null) {
				response = error(request, failure);
			}
			CommitStream stream = new CommitStream(request, response);
			try {
				send(request, response, stream, true);
			} catch (Throwable e) {
				if (request.committed) {
					throw e;
				}
				response = mapped(request, e);
				if (response == null) {
					unmapped = e;
					response = error(request, e);
				}
				stream.reset(response);
				sendMapped(request, response, stream, e);
			}
		} catch (IOException e) {
			LOG.log(Level.DEBUG, "The response could not be sent", e);
			unmapped = e;
			disconnected = true;
		} catch (Throwable e) {
			LOG.log(Level.ERROR, "The response could not be completed", e);
			unmapped = e;
			disconnected = true;
		}
		release(request, unmapped, disconnected);
	}

	private void sendMapped(ServerRequest request, ResponseImpl response, CommitStream stream, Throwable cause)
			throws IOException {
		try {
			send(request, response, stream, false);
		} catch (IOException | RuntimeException e) {
			if (request.committed) {
				throw e;
			}
			// not even the entity of the error can be written
			e.addSuppressed(cause);
			ResponseImpl fallback = error(request, e);
			stream.reset(fallback);
			send(request, fallback, stream, false);
		}
	}

	/** Converts the result of a resource method, see chapter 3.3.3. */
	private static ResponseImpl response(ServerRequest request, Object result) {
		if (result == null) {
			return ResponseImpl.of(Response.noContent().build());
		}
		if (result instanceof Response response) {
			// filters and the server add to it, and the application may return the same object again
			return ResponseImpl.detached(response);
		}
		Object entity = result;
		if (!(result instanceof GenericEntity<?>) && request.resourceMethod != null) {
			Type type = request.resourceMethod.entityType;
			if (!(type instanceof Class<?>) && !(type instanceof TypeVariable<?>) && Types.raw(type).isInstance(result)) {
				entity = new GenericEntity<>(result, type);
			}
		}
		return ResponseImpl.of(Response.ok(entity).build());
	}

	/** Applies the exception mappers, see chapter 3.3.4. Returns {@code null} if there is none. */
	private ResponseImpl mapped(ServerRequest request, Throwable failure) {
		Response own = null;
		if (failure instanceof NoContentException) {
			return ResponseImpl.of(Response.noContent().build());
		}
		if (failure instanceof WebApplicationException e) {
			own = e.getResponse();
			if (own.hasEntity()) {
				return ResponseImpl.detached(own);
			}
		}
		Response response = map(failure);
		if (response == null) {
			response = own;
		}
		if (response != null && response.getStatus() >= 500 && failure.getCause() != null) {
			LOG.log(Level.WARNING, "A request failed with status " + response.getStatus(), failure);
		}
		return response == null ? null : ResponseImpl.detached(response);
	}

	@SuppressWarnings("unchecked")
	private <T extends Throwable> Response map(T failure) {
		ExceptionMapper<T> mapper = (ExceptionMapper<T>) providers.getExceptionMapper(failure.getClass());
		if (mapper == null) {
			return null;
		}
		try {
			Response response = mapper.toResponse(failure);
			return response == null ? Response.noContent().build() : response;
		} catch (RuntimeException e) {
			e.addSuppressed(failure);
			String id = UUID.randomUUID().toString();
			LOG.log(Level.ERROR, "Unexpected error " + id + ": the exception mapper " + mapper.getClass().getName() + " failed", e);
			return Response.serverError().header(ERROR_ID, id).build();
		}
	}

	/** Details are only in the log, they would help an attacker (CWE-209). */
	private static ResponseImpl error(ServerRequest request, Throwable failure) {
		String id = UUID.randomUUID().toString();
		LOG.log(Level.ERROR, "Unexpected error " + id + " in " + (request.resourceMethod == null ? "the request processing"
				: request.resourceMethod.method()), failure);
		return ResponseImpl.of(Response.status(Status.INTERNAL_SERVER_ERROR).header(ERROR_ID, id).build());
	}

	private void send(ServerRequest request, ResponseImpl response, CommitStream stream, boolean filters) throws IOException {
		request.phase = ServerRequest.Phase.RESPONSE;
		if (request.resourceMethod != null) {
			response.addAnnotations(request.resourceMethod.annotations);
		}
		ServerResponse context = new ServerResponse(response, stream);
		if (filters) {
			for (ContainerResponseFilter filter : request.chain().responseFilters()) {
				filter.filter(request, context);
			}
		}
		Object entity = response.getEntity();
		int status = response.getStatus();
		if (entity == null || status == 204 || status == 304 || status < 200) {
			context.getEntityStream().close();
			return;
		}
		if (response.getMetadata().getFirst(HttpHeaders.CONTENT_TYPE) == null) {
			response.getMetadata().putSingle(HttpHeaders.CONTENT_TYPE, responseType(request, response));
		}
		MediaType mediaType = response.getMediaType();
		stream.streaming = entity instanceof StreamingOutput;
		if (stream.head && stream.streaming) {
			// nobody gets what it would write, and it can be endless. Interceptors still see the headers
			stream.skipped = true;
			entity = NOTHING;
		}
		OutputStream out = context.getEntityStream();
		if (stream.streaming && MediaType.SERVER_SENT_EVENTS_TYPE.isCompatible(mediaType)) {
			out = new OwnEventStream(out, request);
		}
		MessageBodies.write(providers, request.chain().writerInterceptors(), entity, entity.getClass(), response.getEntityType(),
				response.getEntityAnnotations(), mediaType, response.getMetadata(), out, request.properties);
		out.close();
	}

	/**
	 * An event stream which the application writes itself with a {@link StreamingOutput}. It never
	 * ends by itself, and nothing but a failing write can tell the application to stop. So it fails
	 * as soon as its request has to end, like the event streams of {@link EventSink} are closed then.
	 */
	private static final class OwnEventStream extends FilterOutputStream {

		private final ServerRequest request;

		OwnEventStream(OutputStream out, ServerRequest request) {
			super(out);
			this.request = request;
		}

		private void check() throws IOException {
			if (request.ended) {
				throw new IOException("The event stream was ended, because its application or a service it uses was removed "
						+ "or the server stops. The client can connect again");
			}
		}

		@Override
		public void write(int b) throws IOException {
			check();
			out.write(b);
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			check();
			out.write(bytes, offset, length);
		}

		@Override
		public void flush() throws IOException {
			check();
			out.flush();
		}
	}

	private MediaType responseType(ServerRequest request, ResponseImpl response) {
		Supplier<List<MediaType>> writable = () -> providers.producible(response.getEntity().getClass(), response.getEntityType(),
				response.getEntityAnnotations());
		List<MediaType> produced = request.resourceMethod == null ? List.of() : request.resourceMethod.produces();
		if (produced.isEmpty()) {
			produced = writable.get();
		}
		if (produced.isEmpty()) {
			produced = List.of(MediaType.WILDCARD_TYPE);
		}
		if (response.getStatus() >= 400) {
			// an error is better reported in another format than replaced by a 406
			try {
				return RequestMatcher.responseType(request.getAcceptableMediaTypes(), produced, writable);
			} catch (WebApplicationException e) {
				return RequestMatcher.responseType(List.of(MediaType.WILDCARD_TYPE), produced, writable);
			}
		}
		return RequestMatcher.responseType(request.getAcceptableMediaTypes(), produced, writable);
	}

	/** Sends the headers of an event stream. Returns {@code null} if another response was already sent. */
	OutputStream openEventStream(ServerRequest request) throws IOException {
		if (!request.responded.compareAndSet(false, true)) {
			return null;
		}
		ResponseImpl response = ResponseImpl.of(Response.ok().type(MediaType.SERVER_SENT_EVENTS_TYPE).build());
		CommitStream stream = new CommitStream(request, response);
		stream.streaming = true;
		request.phase = ServerRequest.Phase.RESPONSE;
		ServerResponse context = new ServerResponse(response, stream);
		for (ContainerResponseFilter filter : request.chain().responseFilters()) {
			filter.filter(request, context);
		}
		return context.getEntityStream();
	}

	/** Completes the request and releases everything which was used for it. */
	void release(ServerRequest request, Throwable unmapped, boolean abort) {
		if (!request.released.compareAndSet(false, true)) {
			return;
		}
		try {
			if (abort && request.asyncResponse != null) {
				request.asyncResponse.disconnected();
			}
			for (CompletionCallback callback : request.completionCallbacks) {
				try {
					callback.onComplete(unmapped);
				} catch (RuntimeException e) {
					LOG.log(Level.WARNING, "A completion callback failed. The request is completed nevertheless, "
							+ "but the callback may not have cleaned up. Correct the callback", e);
				}
			}
		} finally {
			// whatever the callbacks do, the exchange must end and the request must be counted as finished
			end(request, abort);
		}
	}

	private void end(ServerRequest request, boolean abort) {
		try {
			if (abort) {
				request.exchange.abort();
			} else {
				request.exchange.close();
			}
		} finally {
			finished(request);
		}
	}
}
