# Architecture

This page explains how SJRWS is built inside: which class does what, why it exists and how the classes fit together. It is meant for people who want to assess or change the code without reading all of it first. If you only use SJRWS, you do not need it.

All classes are under `org.gecko.sjrws`. They are always named as `module: class`, and the module is also the bundle.

## The guiding ideas

Almost every decision in the code follows from one of these five sentences. If you know them, you can predict most of the classes.

1. **A request runs in one virtual thread from start to end.** There is no pipeline of stages and there are no callbacks in the core. The code is therefore ordinary, blocking Java code, and a stack trace shows the whole path.
2. **The model of an application never changes.** When a resource comes or goes, a new model is created, and the old one finishes its requests. Because of this the path of a request needs no locks.
3. **The HTTP server is replaceable.** The core only knows a small interface (`Exchange`), behind which there is the JDK, Jetty, Netty or a servlet container. The same holds for the client.
4. **No container for dependency injection.** `@Context` and `@Inject` are planned once per class with reflection and after that only executed. The state of a request is held in a `ScopedValue`.
5. **Errors are explained, limits are preset.** Every limit (size, count, time) has a value out of the box, and whoever hits it gets a message that says what to do.

## Modules

```
                         jakarta.ws.rs-api
                                │
                             common                 API types, providers, injection
                    ┌───────────┴───────────┐
                 server                   client
        ┌──────────┼─────────┐      ┌───────┼────────┬─────────┐
   server.jdk  server.jetty  │  client.jdk  client.apache  client.jetty
   server.netty  server.servlet               client.netty
        └──────────┬─────────┘
               whiteboard                 OSGi only: services to applications

   inject, json.nano, json.b, codec       add-ons, each on its own
```

| Module | Task | Depends on |
|---|---|---|
| `common` | everything that server and client share: `Response`, `UriBuilder`, headers, media types, providers, injection | only the Jakarta API |
| `server` | path of a request, matching to the method, interface to the HTTP server, start without OSGi | `common` |
| `server.*` | one HTTP server each behind the interface | `server` and the respective web server |
| `client` | client API, interface to the HTTP client, in OSGi the clients from configurations | `common` |
| `client.*` | one HTTP client each behind the interface | `client` and the respective HTTP client |
| `whiteboard` | the OSGi Jakarta REST Whiteboard: watches services and builds applications from them | `common`, `server` |
| `inject`, `json.*`, `codec` | `@Inject` for OSGi services, JSON, EMF | `common` |

The separation is strict: `server` knows no web server and no OSGi whiteboard, `whiteboard` knows no web server, a transport knows no resources. The classes in `common`, `server` and `client` that use OSGi are never loaded without a framework. That is why these modules also run as ordinary jars on the class path.

## common: what both sides need

| Class | What it does | Why |
|---|---|---|
| `SjrwsRuntimeDelegate` | entry point of the Jakarta API into the implementation: creates `ResponseBuilder`, `UriBuilder`, header converters | The API finds its implementation through exactly this one class |
| `Config` | properties and registered components of an application, a client or a single method | `Configurable` appears in five places in the API and should work the same everywhere |
| `ProviderRegistry` | the providers of a `Config`, sorted by type and priority: readers, writers, ExceptionMappers, ContextResolvers | The selection of the matching provider is defined exactly in the standard and is needed per request |
| `BasicProviders`, `DataSourceProvider`, `XmlSourceProvider` | the readers and writers that every implementation must bring along (`String`, `byte[]`, `InputStream`, `File`, forms and so on) | required by the standard |
| `MessageBodies` | reads and writes an entity through the chain of interceptors down to the reader or writer | server and client do the same here |
| `Injector` | creates instances and fills their fields and setters | see [Injection](#injection) |
| `ContextLookup` | the source of the values for `@Context`, with the `ScopedValue` `CURRENT` for the running request | connects the `Injector` to the request without `common` knowing the server |
| `ResponseImpl`, `ResponseBuilderImpl` | the `Response`, built by the program or received by the client | one type for both directions |
| `Headers`, `MessageHeaders`, `HeaderDelegates`, `HeaderUtil` | case-insensitive headers, typed access, conversion from and to text | headers come from outside and must be read strictly |
| `MediaTypes`, `Variants` | parse, compare and order media types; selection of a variant | basis for matching requests and choosing the response type |
| `UriBuilderImpl`, `UriUtil` | build, encode and normalize URIs | |
| `EntityPartImpl`, `MultipartFormat` | `multipart/form-data` | |
| `Usage` | counts who is using something and releases it only after the last one | basis for nothing disappearing under a running request on unregistration |
| `osgi.UpdateWorker` | runs exactly one update after changes, in a virtual thread that only exists while there is something to do | service events should do no work and hold no lock |
| `osgi.WhiteboardService` | a service of the whiteboard with a counter for everything that was obtained from it | tells when an unregistered service is no longer in use |
| `spi.*` | extension points: `ContextValueProvider`, `InjectionProvider`, `ServerProvider`, `Settings`, `TlsOptions` | what other bundles contribute or what server and client read the same way |

`spi.ServerProvider` resolves a dependency in the wrong direction: the `RuntimeDelegate` in `common` must offer `SeBootstrap`, but the server only exists in the module `server`. `common` therefore only defines the interface, and `server` provides it.

## Server

### The path of a request

```
 Web server (JDK, Jetty, Netty, servlet container)
     │   creates an Exchange per request, calls handle() in a virtual thread
     ▼
 RequestLimiter          at most sjrws.max.requests at the same time, otherwise 503
     ▼
 Router                  checks the request, selects the application with the longest matching path
     ▼
 ApplicationHandler      one per application
     │  1. create the ServerRequest, bind it as a ScopedValue
     │  2. filters before matching (@PreMatching)
     │  3. RequestMatcher: find the resource class and method
     │  4. filters of the method
     │  5. get the instance (InstanceProvider), create the parameters (Parameters)
     │  6. call the method
     │  7. turn the result or exception into a response (ExceptionMapper)
     │  8. response filters, then write the entity (MessageBodies → CommitStream)
     ▼
 Exchange.commit()       status and headers go to the web server, the body follows
```

Steps 2 to 8 are written one below the other in `ApplicationHandler.process` and `respond`. If you want to understand the path, read these two methods.

### The classes

| Class | What it does | Why |
|---|---|---|
| `transport.Exchange` | an HTTP request with its response, implemented by the transport: method, path, headers, reading the body, `commit`, `abort`, `suspend` | the only place where the core sees the web server |
| `transport.ServerTransport` | starts and stops a web server with `ServerOptions` | a service in OSGi, otherwise found through the `ServiceLoader` |
| `transport.ServerOptions` | the settings of a server: address, limits, timeouts, TLS | every transport gets the same values and applies them with its own means |
| `transport.RequestLimiter` | limits the requests handled at the same time; further ones wait briefly and then get 503 | a quick refusal is better than a full heap. For web servers that cannot do this themselves |
| `transport.Watchdog` | ends what a client delays for too long; one virtual thread for everything | for web servers without their own timeout for this |
| `transport.Lingering` | reads and discards the rest of a request whose response closes the connection | otherwise the client loses the response because of a reset |
| `Router` | entry point for all transports: checks the request (size of the headers, path), selects the application, counts the waiting requests | holds the list of applications, which the whiteboard replaces as a whole |
| `ApplicationHandler` | handles the requests of an application, see above | the immutable model of an application with everything that can be computed in advance |
| `ResourceClass`, `ResourceMethod` | the model of a resource class and its methods: path, HTTP method, `@Consumes`, `@Produces`, kind (`SYNCHRONOUS`, `SUSPENDED`, `EVENT_STREAM`), chain of filters and interceptors | annotations are read once, not per request |
| `PathPattern` | a path template as a regular expression | section 3.7.3 of the standard |
| `RequestMatcher` | finds the method for a request and determines the media type of the response | section 3.7.2 of the standard, the most elaborate rule of the specification |
| `ServerRequest` | everything that belongs to a request: `ContainerRequestContext`, `Request`, `HttpHeaders`, `SecurityContext`, properties, what has to be released at the end | one object per request instead of many; it is also the source for `@Context` |
| `UriInfoImpl` | the URI of the request and the state of the matching | |
| `Parameters` | creates the values for `@PathParam`, `@QueryParam`, `@HeaderParam` and the others | the conversion per parameter is planned once |
| `FormData` | the form in the body, URL-encoded or multipart | |
| `InstanceProvider` | supplies the instance of a resource class for a request | without OSGi the `Injector` creates it, in the whiteboard it comes from a service |
| `ServerResponse` | the response as the response filters see it | |
| `CommitStream` | sends the headers as late as possible | a small entity gets a `Content-Length` this way, and an error while writing can still be answered cleanly |
| `UnreadBody` | handles the body of a request that nobody read to the end | |
| `SecurityHeaders` | the response headers recommended by OWASP | security out of the box |
| `AsyncResponseImpl`, `SuspendTimer`, `AsyncReturnAdapter` | waiting requests: state, shared timeout, return types such as `CompletionStage` | see [Threads](#threads) |
| `EventSink`, `Broadcaster`, `OutboundEvent` | Server-Sent Events | |
| `Bootstrap`, `BootstrapComponent` | start without OSGi through `SeBootstrap`, and the same inside OSGi | |

### Why the model is immutable

When it is created, `ApplicationHandler` computes everything that does not depend on the individual request: the patterns of the paths, the sorted providers, per method the chain of filters and interceptors, per class the plan for the injection. After that nothing changes anymore.

When the application changes, the whiteboard builds a new handler and replaces the whole list in the `Router` (`setApplications`). The old handler is shut down with `retire`: it accepts no new requests, finishes the running ones and then reports that it is empty. Only after that are its services returned.

The price is that every change costs a new handler. The gain is that the path of a request works without a lock and a request never sees a half-changed state.

### The transports

Every transport consists of two parts: a class that starts and stops the web server, and an `Exchange` for its request object.

| Module | Classes | Special feature |
|---|---|---|
| `server.jdk` | `JdkTransport`, `JdkExchange` | the HTTP server of the JDK, no further dependency |
| `server.jetty` | `JettyTransport`, `JettyExchange`, `Deadline` | Jetty as a standalone server |
| `server.netty` | `NettyTransport`, `Connections`, `Connection`, `NettyExchange`, `RequestBody`, `ResponseBody` | Netty works with events; `Connection` hands every request to a virtual thread, `RequestBody` and `ResponseBody` turn the events into blocking streams |
| `server.servlet` | `WhiteboardTransport`, `ServletConnector`, `RestServlet`, `ServletExchange`, `ServletTransport` | no server of its own: `ServletConnector` registers servlets with the HTTP Whiteboard, `RestServlet` passes every call on as a `ServletExchange` |

In a servlet container the container decides about address, connections, timeouts and TLS. What exactly a transport has to provide is described under [Custom transports](./transport).

## Whiteboard

The whiteboard turns OSGi services into applications. It works in two separate steps: note the events, and later apply everything in one go.

```
 Service events ──────► Whiteboard          only notes what has changed
                           │
                       UpdateWorker         one virtual thread, combines changes
                           ▼
                        Selection           computes only on the properties:
                           │                which service belongs to which application?
                           ▼
                        Deployment          per application: get the instances of the extensions,
                           │                build the ApplicationHandler
                           ▼
                  Router.setApplications    replace all applications at once
                           ▼
                          Dtos              publish the state as JakartarsServiceRuntime
```

| Class | What it does | Why |
|---|---|---|
| `Whiteboard` | the DS component: tracks applications, resources and extensions, starts the server, registers the `JakartarsServiceRuntime` | only exists with a configuration and a transport |
| `Selection` | decides which services belong to which application: `osgi.jakartars.application.select`, `extension.select`, names, ranking, duplicate paths | works only on the properties, so it calls neither the framework nor the services. Because of this the whole selection can be tested without OSGi |
| `Deployment` | an application with the instances of its extensions and its `ApplicationHandler` | records which services were obtained and returns them when no request uses them anymore |
| `Instances` | the `InstanceProvider` for resources that are services | gets the instance per request, a separate one with prototype scope, and releases it with the request |
| `Server` | the running server with the transport and the settings it was started with | detects whether a change needs a restart of the server |
| `Dtos` | builds the DTOs for the state and the errors | |
| `Settings` | the configuration of the whiteboard | |
| `Extensions` | the types an extension can have | section 151.5 of the OSGi specification |
| `PromiseAdapter` | lets methods return an OSGi `Promise` | |

Two rules are decisive for the life cycles:

- **Events do no work.** A service event only records what has changed and wakes the `UpdateWorker`. Many changes shortly after one another result in one update. While it runs, the whiteboard holds no lock, because the framework and foreign bundles are called during it.
- **Unregistering waits.** When a service is unregistered, the event waits until no request uses it anymore, but only for a limited time. The counters for this are `WhiteboardService` and `Usage` from `common`.

What callers see of this is described under [Service dynamics](./dynamics).

## Injection {#injection}

There is no DI container. The `Injector` from `common` does everything in two steps.

- **Planning, once per class:** `Injector.Plan` records which constructor is used and which fields and setters have to be filled with `@Context`, `@Inject` or one of the `@...Param` annotations. What the class cannot satisfy shows up here and not only at the first request.
- **Executing, per instance:** The plan is only worked through.

For `@Context` there is a special case. Interfaces such as `UriInfo` or `HttpHeaders` are injected as a small proxy that looks up the value on every call through `ContextLookup.CURRENT`. The `ApplicationHandler` binds this `ScopedValue` to the `ServerRequest` for the duration of a request. Because of this a single instance can serve many requests at the same time, and an OSGi service can belong to several applications. What is created for one request only gets the value directly.

Custom types for `@Context` are supplied by a `ContextValueProvider`. `@Inject` for OSGi services is supplied by the module `inject` through the interface `InjectionProvider`.

## Client

### The path of a call

```
 ClientBuilderImpl ─► ClientImpl ─► TargetImpl ─► InvocationBuilder ─► InvocationImpl
                          │                                                │
                     Connections                                   1. ClientRuntime: filters and providers
                     (Connector, threads,                          2. request filters
                      timeouts)                                    3. write the entity (EntityBuffer or BodyPipe)
                          │                                        4. Connector.send() waits for the headers
                     ClientTransport                               5. response filters
                     (jdk, apache, jetty, netty)                   6. read the entity through ResponseStream
```

| Class | What it does | Why |
|---|---|---|
| `ClientBuilderImpl` | creates clients, each with its own connections | |
| `ClientImpl`, `TargetImpl`, `InvocationBuilder` | the objects of the client API, each with its own `Config` | changes to a target must not change the client |
| `ClientRuntime` | the created and sorted components of a `Config` | is computed once per configuration, not per call |
| `InvocationImpl` | a prepared call: carries out the steps above | the counterpart of `ApplicationHandler.process` |
| `ClientRequest`, `ClientResponse` | request and response as the client filters see them | |
| `Connections` | the connections and threads of a client; everything is created on first use | several clients can share them, because an HTTP client needs its own memory and often its own thread |
| `Transports` | finds the `ClientTransport` for a client | |
| `transport.ClientTransport`, `Connector` | interface to the HTTP client: `send` sends a request and waits for the headers | the only place where the core sees the HTTP client |
| `transport.ClientOptions`, `TransportRequest`, `TransportResponse` | settings and the two messages | |
| `EntityBuffer` | collects an entity whose length must be known before sending | |
| `BodyPipe` | passes a streamed entity from the writing thread to the transport, which sends it | holds a few kilobytes at most, the writer waits |
| `ResponseStream` | the entity of the response with a read timeout and a total timeout | the timeout of the HTTP client ends with the headers; a hanging connection would otherwise block the reader forever |
| `Timeouts` | monitors the responses that have not been read to the end yet; one virtual thread for all | |
| `Failures` | says in one sentence why a call got no response, in the same words for every transport | error messages have priority |
| `Invoker` | all asynchronous calls (`async()`, `rx()`) | |
| `SseSource`, `InboundEvent` | receives Server-Sent Events and reconnects | |

The transports (`client.jdk`, `client.apache`, `client.jetty`, `client.netty`) each consist of a class `…ClientTransport` and whatever the respective HTTP client needs in addition. Without a setting, `jdk` is used.

### Clients in OSGi

In the package `client.osgi` clients are created from configurations, with the extensions that are registered as services.

| Class | What it does |
|---|---|
| `ClientWhiteboard` | the component: tracks configurations and extensions, works with an `UpdateWorker` like the server whiteboard |
| `ClientDefinition`, `ClientConfiguration` | the configuration of a client |
| `ClientExtensions` | decides which extensions belong to a client |
| `NamedClient` | registers a `ClientBuilder` and a ready-made `Client` for a client, but only as long as all required extensions are present |
| `ClientRuntime` (in `client.osgi`), `client.runtime.*` | publishes the state of the clients as a service with DTOs |

See [Clients and client binding](./osgi-client).

## Threads {#threads}

### Server

| Thread | Who starts it | How long |
|---|---|---|
| virtual thread `sjrws-…` per request | the transport | for the duration of `handle` |
| platform threads of the web server | the web server | until `stop()`, see the table under [Custom transports](./transport) |
| one virtual thread of the `Watchdog` per server | the transport, if the web server needs it | as long as the server runs |
| one virtual thread of the `UpdateWorker` | the whiteboard | only during an update |

For requests there is no pool and no executor to configure. The number is limited, not the threads:

- `sjrws.max.requests` limits how many requests are in `handle` at the same time (`RequestLimiter`).
- `sjrws.max.suspended` limits requests that wait for their response without a thread, and event streams, together (`Router`).
- `sjrws.application.max.requests` additionally limits the requests of a single application (`ApplicationHandler`), so that a slow application does not take all the slots from the others. See [Limit per application](./configuration#limit-per-application).

A request with `@Suspended AsyncResponse`, a method with `CompletionStage` as its result and an event stream give their thread back as soon as the method returns. The response is written later by the thread that calls `resume` or delivers the result. The shared timeout for this is managed by `SuspendTimer` without a thread of its own: all of them wait equally long, so the oldest one always expires first, and one timer for that one is enough.

### Client

| Thread | Who starts it | What for |
|---|---|---|
| the thread of the caller | the application | synchronous calls run there, including filters and reading the entity |
| virtual threads `sjrws-client-…` | `Connections` | entities that are sent as a stream, and whatever else the client does itself |
| one virtual thread of `Timeouts` | `Connections` | only as long as there are responses to monitor |
| threads of the HTTP client | the transport | depending on the transport, `apache` needs none |

You can give the client an `ExecutorService` with `ClientBuilder.executorService(...)`. It only runs the asynchronous calls of the application (`async()`, `rx()`, `submit`), not the internal work of the client, and may therefore be small. When the client is closed, it is left untouched.

All settings for this are described under [Configuration](./configuration).

## Comparison with Jersey

The comparison describes the structure, not the quality. Jersey is the reference implementation and can do considerably more.

| Topic | Jersey with HK2 | SJRWS |
|---|---|---|
| Injection | a DI container (HK2, through `InjectionManager`) with scopes, binders and proxies generated at runtime; almost every building block is a service in the container | `Injector` with one plan per class; state of the request in the `ScopedValue` |
| Path of a request | a chain of stages (`Stage`) that is executed in the `ServerRuntime` with callbacks and its own request scope | straight code in a virtual thread: `ApplicationHandler.process` |
| Model | `ResourceConfig` and a resource model that is built at startup and can be replaced through `reload` | immutable `ApplicationHandler` that is replaced on every change |
| Connection to the server | `Container` and `ContainerProvider` per web server | `ServerTransport` and `Exchange` |
| Connection to the HTTP client | `Connector` and `ConnectorProvider` | `ClientTransport` and `Connector` |
| Threads on the server | threads of the web server, plus executor providers for asynchronous requests and timers | one virtual thread per request, no pool |
| OSGi | a separate layer (`org.eclipse.osgitech.rest`) that embeds Jersey and HK2 into the whiteboard and reloads the application on changes | `whiteboard` builds directly on the core |
| Extensibility | very large: custom binders, scopes, model processors, many modules | deliberately small: the extension points of the standard, plus `spi` and the transports |

What follows from this:

- **Less code and fewer dependencies.** The core (`common`, `server`, `client`, `whiteboard`) has around 21,000 lines and needs nothing apart from the Jakarta API.
- **Java 25 is required.** Virtual threads and `ScopedValue` carry the structure.
- **What Jersey offers through HK2 does not exist:** `AbstractBinder`, `@RequestScoped`, `ResourceConfig`, the Jersey-specific modules. The counterparts are listed under [Migration from Jersey](./migration).
- **Blocking code is the normal case.** A resource method may block, and it only occupies a virtual thread while doing so. Long computation on many requests at the same time is limited by `sjrws.max.requests`.

## Where to start reading

| Question | Entry point |
|---|---|
| How is a request handled? | `server: ApplicationHandler.handle`, `process`, `respond` |
| How is the method found? | `server: RequestMatcher.match` |
| How does a request come in from the web server? | `server: Router.handle` and the `…Exchange` of the transport |
| How does an application come out of services? | `whiteboard: Whiteboard` (update), then `Selection` and `Deployment` |
| How does `@Context` work? | `common: Injector`, `ContextLookup` |
| How does a client call run? | `client: InvocationImpl.invoke` |
| Where are the limits and timeouts? | `server: transport.ServerOptions`, `client: transport.ClientOptions` |
