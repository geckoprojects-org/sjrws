# Migration from the Jersey whiteboard

SJRWS replaces `org.eclipse.osgitech.rest` together with Jersey and HK2. Resources, extensions and applications according to chapter 151 stay as they are. The bundles and the configuration have to be changed.

## Bundles

| Before | With SJRWS |
|---|---|
| `org.eclipse.osgitech.rest`, `org.glassfish.jersey.*`, `org.glassfish.hk2.*`, `javassist`, `aopalliance-repackaged` | `common`, `server`, `client`, `whiteboard` |
| `org.eclipse.osgitech.rest.jetty` | `server.jdk`, `server.jetty` or `server.netty` |
| `org.eclipse.osgitech.rest.servlet.whiteboard` | `server.servlet` |
| `org.eclipse.osgitech.rest.sse` | included in the core |
| `jersey-media-json-binding`, `jersey-media-json-jackson` | `json.b`, `json.nano` or the providers of Jackson |
| `org.eclipse.fennec.codec.rest` | [`codec`](./json#emf) and `org.eclipse.fennec.codec.rest.base` |
| `jakarta.ws.rs-api` 3.1 | `jakarta.ws.rs-api` 4.0 |
| `org.osgi.service.jakartars` 2.0.0 | **remove**, see below |

- **The API bundle `org.osgi.service.jakartars` 2.0.0 must be removed.** The packages `org.osgi.service.jakartars.runtime`, `.runtime.dto`, `.whiteboard`, `.whiteboard.annotations` and `.whiteboard.propertytypes` are exported by `whiteboard` itself, and `org.osgi.service.jakartars.client` is exported by `client`. The published bundle cannot be resolved with Jakarta REST 4. It remains usable as a dependency for compiling.
- Bundles that import `jakarta.ws.rs` only up to version 4 (`[3.1,4)`) must be rebuilt. The bundles of SJRWS import `[4.0,6)`.
- Which bundles each variant needs exactly is described under [Operations](./operations#variants).

## Configuration

The old PIDs have no effect, and no `jersey.*` property is evaluated. SJRWS knows one PID for all transports: `org.gecko.sjrws.whiteboard`. Without a configuration the server does not start, but the configuration may be empty. All new settings with their default value and reason are described under [Configuration](./configuration).

| Before | With SJRWS |
|---|---|
| PID `JakartarsWhiteboardComponent` (standalone Jetty, bundle `org.eclipse.osgitech.rest.jetty`) | PID `org.gecko.sjrws.whiteboard` with `server.jdk`, `server.jetty` or `server.netty` |
| Factory PID `JakartarsServletWhiteboardRuntimeComponent`, for example `JakartarsServletWhiteboardRuntimeComponent~demo` (bundle `org.eclipse.osgitech.rest.servlet.whiteboard`) | the same PID `org.gecko.sjrws.whiteboard` with `server.servlet` |
| Condition `osgi.condition.id=jersey.runtime` | dropped. Remove references to it |

### Standalone server

| `JakartarsWhiteboardComponent` | Default | SJRWS | Default |
|---|---|---|---|
| `jersey.schema` | `http` | dropped, `https` follows from `sjrws.tls.*` | |
| `jersey.host` | `localhost` | `sjrws.host` | `localhost` |
| `jersey.port` | `8181` | `sjrws.port` | `8080` |
| `jersey.context.path` | `/rest` | `sjrws.context.path` | **empty** |
| `jersey.jakartars.whiteboard.name` | `Jersey REST` | dropped, see below | |
| `jersey.disable.sessions` | `true` | dropped, standalone servers have no sessions | |

### Servlet Whiteboard

| `JakartarsServletWhiteboardRuntimeComponent` | Default | SJRWS | Default |
|---|---|---|---|
| `jersey.context.path` | `/` | `sjrws.context.path` | empty |
| `jersey.jakartars.whiteboard.name` | `Jersey REST` | dropped, see below | |
| `osgi.http.whiteboard.target` | none | same name | none |

Address and port belong to the servlet container as before, for example `org.osgi.service.http.port` of Apache Felix HTTP. `sjrws.host` and `sjrws.port` have no effect in the Servlet Whiteboard. `sjrws.tls.*` must not be set there, otherwise the whiteboard does not start: TLS and client certificates remain the container's business, for example `org.apache.felix.https.*`.

- Before, one REST whiteboard was created per configuration of the factory and per matching `HttpServiceRuntime`. SJRWS has one configuration and one whiteboard. With several Servlet Whiteboards, `osgi.http.whiteboard.target` selects the desired one. If the filter matches several or is missing, the applications are reachable in all matching ones, and one `JakartarsServiceRuntime` lists the addresses of all of them in `osgi.jakartars.endpoint`.
- If there are servlets of your own in the same container, for example one with the pattern `/*`, SJRWS needs its own `sjrws.context.path`, for example `/rest` as before. Then it only occupies the paths below it. Without its own path SJRWS registers its servlet for the root with the lowest `service.ranking`: a foreign servlet on `/*` always wins there, regardless of the start order, and resources of the default application are then not reachable. Applications with their own base path keep their path.
- **Whoever registers filters or other extensions on a `ClientBuilder` needs an instance of their own:** `@Reference(scope = ReferenceScope.PROTOTYPE_REQUIRED)`. If two components share a builder, SJRWS reports the second registration of the same class with "is already registered, the registration is ignored", and the settings of one take effect in the other.
- **Never register or unregister services under a lock that a service listener of your own also takes.** On every change the whiteboard changes the properties of the `JakartarsServiceRuntime` (`service.changecount`), and the framework delivers this event synchronously. Whoever unregisters an application under a lock and takes the same lock in the listener for the `JakartarsServiceRuntime` blocks the update: the unregistration then only returns after `sjrws.shutdown.timeout`, with a WARNING that names exactly this case. Jersey did not notice this, because it does not wait for the update when unregistering.
- Custom event streams made of `AsyncResponse` and `StreamingOutput` with the type `text/event-stream` keep running as before. If their service is unregistered or the whiteboard is stopped, the next `write` or `flush` fails with an `IOException`.
- `osgi.http.whiteboard.target` is passed on to the servlets and contexts that SJRWS registers. The filter stays the same, for example `(id=demowb)`.
- Every application gets its own servlet context and its own [sessions](./osgi#sessions).

### The name of the whiteboard

The old whiteboard did not evaluate `jersey.jakartars.whiteboard.name`, but published it on the `JakartarsServiceRuntime` like every property of the configuration. Services could use it to select the whiteboard in `osgi.jakartars.whiteboard.target`. SJRWS also publishes all properties whose name does not start with `sjrws.`. Whoever uses such a filter copies the property unchanged into the new configuration or chooses a name of their own:

```json
{
  "org.gecko.sjrws.whiteboard": {
    "sjrws.context.path": "rest",
    "jersey.jakartars.whiteboard.name": "demo"
  }
}
```

```java
@JakartarsWhiteboardTarget("(jersey.jakartars.whiteboard.name=demo)")
```

::: warning Three defaults are different
- `jersey.host` was only a part of the published address, the old server listened on all addresses anyway. `sjrws.host` determines where the server really listens. For access from other machines `0.0.0.0` is needed.
- Without `sjrws.context.path` the resources are directly under `/` and not under `/rest`.
- Without a setting the port is `8080` and not `8181`.
:::

### Before and after

Standalone server:

```json
{
  "JakartarsWhiteboardComponent": {
    "jersey.port": 8081,
    "jersey.jakartars.whiteboard.name": "demo",
    "jersey.context.path": "demo"
  }
}
```

```json
{
  "org.gecko.sjrws.whiteboard": {
    "sjrws.host": "0.0.0.0",
    "sjrws.port:Integer": 8081,
    "sjrws.context.path": "demo"
  }
}
```

Servlet Whiteboard with Apache Felix HTTP. The block `org.apache.felix.http~demo` stays as it is:

```json
{
  "JakartarsServletWhiteboardRuntimeComponent~demo": {
    "jersey.jakartars.whiteboard.name": "Demo Jakarta REST Whiteboard",
    "jersey.context.path": "rest",
    "osgi.http.whiteboard.target": "(id=demowb)"
  }
}
```

```json
{
  "org.gecko.sjrws.whiteboard": {
    "sjrws.context.path": "rest",
    "osgi.http.whiteboard.target": "(id=demowb)"
  }
}
```

Whether the migration was successful is shown by the steps under [Operations](./operations#is-it-running).

## Code

| Before | With SJRWS |
|---|---|
| `AbstractBinder`, `Factory`, `@RequestScoped` | [`ContextValueProvider`](./json#custom-types-for-context) |
| `@Inject` with HK2 | [`@Inject` for OSGi services](./inject), `@Reference` or `@Context` |
| `ResourceConfig`, `ServerProperties`, `ClientProperties` | `Application`, `Feature` and the [settings](./configuration) |
| `org.glassfish.jersey.media.multipart` | `EntityPart` from Jakarta REST |
| Clients through `ClientBuilder` as a service | unchanged, plus [custom clients by configuration](./osgi-client) |

What differs in behavior is described under [Compatibility](./tests#differences-from-the-jersey-based-whiteboard).
