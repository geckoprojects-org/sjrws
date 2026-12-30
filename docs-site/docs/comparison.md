# Comparison with Jersey

This page shows how Jersey and SJRWS solve the same tasks: structure, path of a request, path of a client call, injection, life cycles and OSGi. It describes the architecture, not the quality. Jersey is the reference implementation of long standing and can do considerably more.

The basis are the sources of Jersey 3.1, 4.x and 5.0, of HK2 and of the OSGi whiteboard on Jersey (`org.eclipse.osgitech.rest`). In the classes named here, the three versions do not differ in structure. Measured values are under [Resource consumption](./resources), help with switching under [Migrating from Jersey](./migration).

## At a glance

| Topic | Jersey with HK2 | SJRWS |
|---|---|---|
| Injection | DI container (HK2) behind `InjectionManager` | `Injector` with one plan per class |
| Path of a request | chain of stages (`Stage`) in the `ServerRuntime` | straight code in `ApplicationHandler.process` |
| State of the request | `RequestScope` with a `ThreadLocal` | `ScopedValue` |
| Change of the application | `reload`: shut down the old one, build the new one | build the new one, exchange it, let the old one finish |
| Connection to the server | `Container`, `ContainerProvider`, `ContainerResponseWriter` | `ServerTransport`, `Exchange` |
| Connection to the HTTP client | `Connector`, `ConnectorProvider` | `ClientTransport`, `Connector` |
| Threads for requests | those of the web server | one virtual thread per request |
| OSGi | a layer of its own around Jersey and HK2 | `whiteboard` on the same core |
| Java | 11, 17 or 21, depending on the version | 25 |

## Structure

```mermaid
flowchart TB
    subgraph j["Whiteboard on Jersey"]
        direction TB
        jw["org.eclipse.osgitech.rest"] --> jc["jersey-container-servlet"] --> js["jersey-server"] --> jco["jersey-common"]
        jcl["jersey-client"] --> jco
        js --> jh["jersey-hk2"]
        jh --> hk["hk2-locator, hk2-api, hk2-utils,<br/>javassist, aopalliance"]
    end
    subgraph s["SJRWS"]
        direction TB
        sw["whiteboard"] --> ss["server"] --> sc["common"]
        st["server.jdk, .jetty,<br/>.netty or .servlet"] --> ss
        scl["client"] --> sc
    end
```

In Jersey the container for dependency injection is the centre: filters, readers and writers, executors and resources are registered with the `InjectionManager` and fetched from it. When an application starts, more than 20 `BootstrapConfigurator`s fill it one after the other (`ApplicationHandler.initialize`). HK2 creates proxies for request-scoped objects at run time with Javassist.

SJRWS has no container. What belongs together knows each other through constructors, and what the application contributes is in the `ProviderRegistry`.

## The path of a request

```mermaid
flowchart TB
    subgraph j["Jersey"]
        direction TB
        j1["ServletContainer / Container<br/>creates ContainerRequest"] --> j2["ApplicationHandler.handle"]
        j2 --> j3["ServerRuntime.process<br/>opens the RequestScope"]
        j3 --> j4["Stage: ReferencesInitializer"]
        j4 --> j5["Stage: ContainerFilteringStage<br/>filters before matching"]
        j5 --> j6["Stage: RoutingStage<br/>finds the endpoint"]
        j6 --> j7["Stage: ContainerFilteringStage<br/>global request filters"]
        j7 --> j8["ResourceMethodInvoker<br/>its own filters, method"]
        j8 --> j9["Responder<br/>stages of the response, entity"]
        j9 --> j10["ContainerResponseWriter"]
    end
    subgraph s["SJRWS"]
        direction TB
        s1["Transport<br/>creates Exchange"] --> s2["RequestLimiter, Router"]
        s2 --> s3["ApplicationHandler.handle<br/>binds the ScopedValue"]
        s3 --> s4["process: filters before matching"]
        s4 --> s5["process: RequestMatcher"]
        s5 --> s6["process: filters of the method"]
        s6 --> s7["process: instance, parameters, method"]
        s7 --> s8["respond: filters, entity"]
        s8 --> s9["Exchange.commit"]
    end
```

The steps are the same, because the standard prescribes them. The difference is how they are connected:

- **Jersey** builds a chain of `Stage` objects at start-up. `Stages.process` passes a `RequestProcessingContext` from one to the next, and at the end the chain yields an `Endpoint` which is executed. New steps can be hooked in, for example for monitoring (`RequestEventListener`). In a stack trace you see the machinery.
- **SJRWS** calls the steps one after the other in one method. Nothing can be hooked in apart from filters and interceptors. In a stack trace you see the path.

A limit for requests at the same time is a matter of the web server in Jersey. In SJRWS the `RequestLimiter` in front of the core sets it, the same way for every transport.

### Asynchronous requests

In both, a method with `@Suspended` gives its thread back. In Jersey the `AsyncResponder` in the `ServerRuntime` manages the waiting request, and a timeout is a task in the `jersey-background-task-scheduler` (`JerseyRequestTimeoutHandler`). For `@ManagedAsync` there is a pool of its own (`jersey-server-managed-async-executor`). SJRWS has `AsyncResponseImpl` and one common timer (`SuspendTimer`). It needs nothing like `@ManagedAsync`, as every method already runs in a thread of its own.

## The path of a client call

| Step | Jersey | SJRWS |
|---|---|---|
| Objects of the API | `JerseyClient`, `JerseyWebTarget`, `JerseyInvocation` | `ClientImpl`, `TargetImpl`, `InvocationImpl` |
| Prepared state | `ClientRuntime` with an `InjectionManager` of its own | `ClientRuntime` with a `ProviderRegistry` |
| Filters | stages in `ClientRuntime.invoke`, within the `RequestScope` | called one after the other in `InvocationImpl` |
| HTTP | `Connector.apply`, by default `HttpUrlConnector` on `HttpURLConnection` | `Connector.send`, by default on `java.net.http.HttpClient` |
| Asynchronous calls | pool `jersey-client-async-executor`, without a limit by default | one virtual thread per call |
| Limits for the response | timeouts of the connector | in addition size, minimum data rate and total time |

In both you can pass an `ExecutorService` for asynchronous calls with `ClientBuilder.executorService(...)`.

## Injection

```mermaid
flowchart TB
    subgraph j["Jersey"]
        direction TB
        a1["Binder: which type,<br/>which scope"] --> a2["InjectionManager<br/>(HK2 ServiceLocator)"]
        a2 --> a3["looks up the service,<br/>creates it with its dependencies"]
        a3 --> a4["proxy for request-scoped objects,<br/>RequestScope finds the current one"]
    end
    subgraph s["SJRWS"]
        direction TB
        b1["Injector.Plan<br/>once per class"] --> b2["fill fields and setters"]
        b2 --> b3["small proxy for interfaces,<br/>ContextLookup.CURRENT finds the request"]
    end
```

- **HK2** is a general container: own binders, scopes, qualifiers, factories and interceptors. In exchange it manages every building block, and creating a proxy class at run time costs time and memory.
- **SJRWS** only knows what the standard needs: `@Context`, the parameter annotations and `@Inject` through one interface (`InjectionProvider`). There is no `AbstractBinder` and no `@RequestScoped`.
- The state of a request is in a `ThreadLocal` in Jersey, which has to be set and removed for every thread (`RequestScope.runInScope`). In SJRWS a `ScopedValue` is bound for the duration of a call and cannot be forgotten.

## Life cycles

What happens if a resource is added while requests are running?

```mermaid
sequenceDiagram
    participant C as Change
    participant J as Jersey (reload)
    participant S as SJRWS
    C->>J: new configuration
    Note over J: shut down the old application
    Note over J: build the new application
    Note over J: the new one handles requests
    C->>S: new state of the services
    Note over S: build the new ApplicationHandler
    Note over S: exchange it in the Router
    Note over S: the old one finishes its requests, then its services are returned
```

- **Jersey** ends the old application in `ServletContainer.reload` before it builds the new one. The whiteboard on Jersey protects this with a lock in `WhiteboardServletContainer`: a reload waits for the running requests, and new requests wait for the reload. If building fails, the application has to be set up again.
- **SJRWS** builds the new handler next to the old one. Requests do not wait for a change. If building fails, the whiteboard finds the service which causes it, reports it, and the application runs without it (see [Troubleshooting](./troubleshooting)).

## OSGi

| Topic | Whiteboard on Jersey | SJRWS |
|---|---|---|
| Services to applications | `JerseyServiceRuntime` with `JerseyApplicationProvider`, `JerseyResourceProvider`, `JerseyExtensionProvider` | `Selection` computes on the properties only, `Deployment` gets the services |
| Resource as a service | `PrototypeServiceBinder` registers an `InjectableFactory` per class with HK2 | `Instances` gets the instance and returns it after the request |
| Per application | an `ApplicationHandler` of Jersey with an `InjectionManager` | an `ApplicationHandler` of SJRWS |
| Server | Servlet Whiteboard or a Jetty of its own | Servlet Whiteboard, JDK, Jetty or Netty |
| Configured clients | no | [clients from configurations](./osgi-client) with extensions as services |

Jersey and HK2 come from a world with one class path. The whiteboard therefore has to start their bundles and set the class loader of the thread. SJRWS consists of bundles without such needs, and without OSGi the same classes run on the class path.

## What follows from this

- **Less code and fewer dependencies.** The core (`common`, `server`, `client`, `whiteboard`) has around 21,500 lines including comments and needs nothing apart from the Jakarta API. In Jersey `core-common`, `core-server` and `core-client` have around 160,000 lines, HK2 not included.
- **Java 25 is required.** Virtual threads and `ScopedValue` carry the structure.
- **Blocking code is the normal case.** A resource method may block and only occupies a virtual thread. More under [Threads and limits](./threads).
- **What Jersey offers through HK2 does not exist:** own binders and scopes, `ResourceConfig`, monitoring events, model processors and the modules of Jersey. If you need them, stay with Jersey.
