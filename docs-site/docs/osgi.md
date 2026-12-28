# OSGi whiteboard

The whiteboard implements chapter 151 of the OSGi Compendium. In OSGi, SJRWS consists of components for Declarative Services; without OSGi, none of that is loaded.

## Bundles

- `org.gecko.sjrws.common`, `.server`, `.whiteboard`, and `.client` for clients
- a transport for the server, for example `org.gecko.sjrws.server.jdk`
- a transport for the client, for example `org.gecko.sjrws.client.jdk`
- `jakarta.ws.rs-api` 4.0 (5.0 additionally needs the CDI API as a bundle, but no container)
- `org.osgi.util.promise` and `org.osgi.util.function`, the OSGi API requires them
- Declarative Services 1.5, for example `org.apache.felix.scr` 2.2 together with `org.osgi.service.component` 1.5
- a ConfigurationAdmin, for example `org.apache.felix.configadmin`

`whiteboard` and `client` bring the API packages `org.osgi.service.jakartars.*` themselves. The bundle `org.osgi.service.jakartars` 2.0.0 is not needed and also cannot be resolved with Jakarta REST 4.

## In a bnd workspace {#bnd-library}

For bnd workspaces SJRWS brings two libraries. The bundle `org.gecko.sjrws.library.workspace` has to be in a repository of the workspace, for example in its Maven index as `org.geckoprojects.sjrws:org.gecko.sjrws.library.workspace:<version>`. Then one line in `cnf/build.bnd` adds a repository with all bundles of SJRWS in that version and with the libraries they need at run time (Jakarta REST API, promises, Jetty, Netty, Apache HttpClient, JSON):

```
-library: geckoSJRWS
```

In the `bnd.bnd` of a project, a second library puts the APIs on the build path, and nothing of the implementation:

```
-library: enableSJRWS          # Jakarta REST and the Jakarta REST Whiteboard, for resources and extensions
-library: enableSJRWSClient    # Jakarta REST and the client API of the OSGi specification
```

Which bundles run is decided by the `.bndrun` file as usual, see [Bundles](#bundles) above.

## Starting the server

**The server starts only when there is a configuration.** It may be empty, then the [default values](./configuration) apply. This way no port opens without being asked for, and the server does not start first with default values and then once more with the right ones.

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.port:Integer": 8080
  }
}
```

If the server does not start, `scr:info org.gecko.sjrws.whiteboard.Whiteboard` in the Gogo shell shows whether the configuration or a transport is missing. If a changed configuration is invalid, the server keeps running with the previous one, and the reason is in the log.

If the port is in use, this is logged once as `ERROR`. Until the server runs, there is no `JakartarsServiceRuntime`. SJRWS retries on its own, first after one second, then at growing intervals of up to 30 seconds. Often it is just the previous process still holding the port for a moment. Otherwise it helps to stop the other program or to change `sjrws.port`.

| Property | Meaning |
|---|---|
| `sjrws.context.path` | path in front of all applications |
| all names that do not start with `sjrws.`, `.`, `service.` or `component.` | are published on the `JakartarsServiceRuntime`. The `sjrws.*` properties never are, they can contain passwords |

If only properties for the `JakartarsServiceRuntime` change, the server keeps running, and open connections stay intact. Every change to `sjrws.*` restarts it. All settings are under [Configuration](./configuration), setup and troubleshooting under [Operations](./operations).

The `JakartarsServiceRuntime` is registered before the first application can be reached. Only then does the whiteboard know all its properties, for example `service.id`, with which a filter can select it in `osgi.jakartars.whiteboard.target`. Its DTO is still empty at this moment, the applications follow with the next `service.changecount`.

If there are several transports, the one with the highest `service.ranking` wins. If it disappears, the next one takes over.

## Resources and extensions

```java
@Component(service = Hello.class, scope = ServiceScope.PROTOTYPE)
@JakartarsResource
@Path("hello")
public class Hello {
	@GET
	public String get() {
		return "Hallo";
	}
}
```

A resource with `ServiceScope.PROTOTYPE` lives for exactly one request and may have request parameters as fields. A singleton is shared by all requests, only `@Context` is set on it.

Filters in `osgi.jakartars.application.select`, `osgi.jakartars.extension.select` and `osgi.jakartars.whiteboard.target` ignore case in the names of the properties, as everywhere in OSGi.

### The default application

Resources without `osgi.jakartars.application.select` belong to the application `.default` under `/`. Your own `Application` service with the name `.default` replaces it. This also applies if this service itself cannot be used, for example because it is faulty or locked: its resources then do not silently end up in the built-in application, but cannot be reached, and the reason is in the DTO. The specification does not define this case.

### `@Context` in your own threads

Parameters of a resource method and fields of an instance that lives for only one request get the value of the request itself for `UriInfo`, `HttpHeaders`, `Request`, `SecurityContext`, `ResourceInfo` and `ContainerRequestContext`. It is valid in every thread, also in one that the application starts, until the response is complete.

Whatever all requests share, that is singletons, filters and other providers, gets a proxy. It finds the request only in the thread that processes it, and in everything that SJRWS calls itself: filters, interceptors, `MessageBodyWriter`, `TimeoutHandler`, `CompletionCallback`, `ConnectionCallback` and the writing of events, no matter which thread sends them. In a thread of the application's own, the proxy reports `IllegalStateException`. If you need values of the request there, read them beforehand or take them as parameters of the method. The same applies to `ResourceContext`, to values of a `ContextValueProvider` and to objects of the transport such as `HttpServletRequest`.

### `@PostConstruct` and `@PreDestroy`

For instances that SJRWS creates itself, it calls methods without parameters that have `jakarta.annotation.PostConstruct` and `jakarta.annotation.PreDestroy`. No further dependency is needed for that.

| Instance | `@PostConstruct` | `@PreDestroy` |
|---|---|---|
| Resource or sub-resource from a class, per request | after the injection, before the method | as soon as the response is complete, also after errors and aborts |
| Provider or feature from `Application.getClasses()` | when the application is set up | when the application is replaced or ended and its last request is finished |

This does not apply to OSGi services and to instances from `getSingletons()`, their life cycle is determined by whoever created them.

## Servlet Whiteboard

With `org.gecko.sjrws.server.servlet`, the REST whiteboard runs in the existing Servlet Whiteboard, for example Apache Felix HTTP. Properties that start with `osgi.http.whiteboard.` are passed on to the servlet. This can be used, for example, to select a servlet context.

If there are several `HttpServiceRuntime`, `osgi.http.whiteboard.target` in the configuration of the whiteboard selects the desired ones, for example `(id=demowb)`. `osgi.jakartars.endpoint` names exactly the addresses of the selected ones, and follows them when they change. Without the filter, it is all of them. If it matches none, there is no `JakartarsServiceRuntime` until a matching one appears, see [Configuration](./configuration#only-certain-transports).

If the whiteboard shares the container with servlets of others, `sjrws.context.path` gives it a path of its own, and it then occupies only this path. TLS and client certificates are the container's business, `sjrws.tls.*` is rejected here. The application reads the certificate checked by the container from `@Context HttpServletRequest` with the attribute `jakarta.servlet.request.X509Certificate`.

### Sessions

Every application gets its own servlet and its own servlet context under its path. With that it also has its own sessions: `invalidate()` ends only the session of this application. The application at the root `/` is in the default context of the container.

With `sjrws.session.shared=true`, all applications of the whiteboard share one context and the sessions. This also applies if the configuration specifies a context with `osgi.http.whiteboard.context.select`. Both are logged at startup. A vulnerability in one application then also affects the sessions of the others.

- For a shared login, OpenID Connect is the better way than shared sessions.
- After the login, the application should call `HttpServletRequest.changeSessionId()`. Otherwise someone could continue to use a session ID known beforehand (session fixation).

::: warning Servlet filters apply only in their context
Without further settings, a servlet filter, for example for the login, takes effect only in the default context and therefore **not** for applications with their own context. It must select them, for example with `osgi.http.whiteboard.context.select=(osgi.http.whiteboard.context.name=*)` for all contexts. A `ContainerRequestFilter` together with `osgi.jakartars.extension.select` is safer: if it is missing, the application cannot be reached.
:::
