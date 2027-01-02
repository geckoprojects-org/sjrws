# Configuration

This page is the reference for all settings of SJRWS: names, defaults, ranges and reasons are only given here. Each group has a table for looking things up and, below it, a table with the reason for the default and the consequences of a change. How to build a system with them, monitor it and fix errors is described under [Operations](./operations). The use of TLS in the application is described under [TLS](./tls), the behavior of the whiteboard under [Whiteboard](./osgi).

## Where the settings are

| Variant | Location of the settings |
|---|---|
| Server in the OSGi whiteboard | Configuration with the PID `org.gecko.sjrws.whiteboard` |
| Named client in OSGi | one configuration of the factory PID `org.gecko.sjrws.client` per client |
| Server without OSGi | `SeBootstrap.Configuration`, see [Without OSGi](#without-osgi) |
| `RestServlet` in a servlet container | Init parameters of the servlet and `Application.getProperties()`. Init parameters take precedence |
| Client without OSGi | `ClientBuilder.property(...)` and the methods of the builder |

SJRWS reads no system properties of its own and no environment variables. The only system properties are listed under [Settings of the JDK server](#settings-of-the-jdk-server).

## Rules for all values

- Everything has a default. An empty value counts as a missing one.
- Numbers may be numbers or strings. In the OSGi Configurator you write `"sjrws.port:Integer": 8080` or `"sjrws.port": "8080"`.
- Switches are `true` or `false`, case does not matter. Any other value is an error, so that a typo does not switch off a protection.
- Lists are an array, a collection or a string with commas.
- **An invalid value is never replaced silently.** The message names the property, for example `sjrws.port is not in the range from 0 to 65535`, `sjrws.max.requests is not a number` or `sjrws.security.headers is neither true nor false`.

What happens with an invalid value:

| Where | Consequence |
|---|---|
| Whiteboard, first configuration | The component does not become active, there is no server and no `JakartarsServiceRuntime`. The message is in the log of Declarative Services |
| Whiteboard, changed configuration | The server keeps running with the previous one. The log contains `ERROR`: `The new configuration of org.gecko.sjrws.whiteboard is not valid, the previous one is kept: …` |
| Named client in OSGi | The client does not exist as a service. It is listed with the message in the DTO of the `JakartarsClientRuntime` and in the log, see [Clients](./osgi-client#finding-errors) |
| `SeBootstrap.start` | The returned `CompletionStage` completes with the `IllegalArgumentException` |
| `ClientBuilder.build()` | throws the `IllegalArgumentException` |

## Server

The names are constants in `org.gecko.sjrws.server.transport.ServerOptions` in the bundle `server`.

### Address and path

| Property | Default | Range | Meaning |
|---|---|---|---|
| `sjrws.host` | `localhost` | name or address | Address the server listens on. `0.0.0.0` for all |
| `sjrws.port` | `8080` | `0` to `65535` | `0` picks a free port |
| `sjrws.context.path` | empty | path | whiteboard only: path in front of all applications. Leading and trailing `/` and a `/*` at the end are removed |
| `sjrws.allowed.hosts` | see below | list | allowed names in the `Host` header, `*` for all. Otherwise 421 |

| Property | Why this default | When to change it, and what it costs |
|---|---|---|
| `sjrws.host` | A service that nobody has configured is not reachable from the network | `0.0.0.0` or a fixed address for access from other machines and in every container. After that the server is on the network without further protection: check authentication, TLS and `sjrws.allowed.hosts` |
| `sjrws.port` | usual port for HTTP without special privileges | in case of a conflict or for several servers. With `0` the chosen port is only in `osgi.jakartars.endpoint`, clients have to read it there. With TLS `8443` is usual, without OSGi that is the default |
| `sjrws.context.path` | Without a value each application is located exactly under its `osgi.jakartars.application.base` | when several services share one address or during [migration](./migration), where `/rest` was the default. All addresses change, otherwise clients get 404 |
| `sjrws.allowed.hosts` | protects a server on loopback against DNS rebinding: otherwise a foreign web page can send the browser to `localhost` | behind a reverse proxy on the same machine, enter the public name. For a server on the network, enter the real names if browsers use it. `*` switches the check off |

::: warning Reachable only from the same machine
By default the server listens on `localhost`. **In a container it is therefore not reachable from outside**, even if the port is published. For access from the network you set `sjrws.host=0.0.0.0`. At startup the log says when the server is only reachable locally.
:::

The default of `sjrws.allowed.hosts` depends on `sjrws.host`:

- If the server listens only on loopback, only `localhost`, `127.0.0.1`, `[::1]`, `::1` and the configured address are allowed in the `Host` header. What counts is the address and not how it is written: `127.0.0.2`, `0:0:0:0:0:0:0:1` or a name that points to such an address are loopback as well.
- If it listens on another address, every name is allowed.
- A request with another name gets 421. A port in the `Host` header and the case do not matter. Only an existing `Host` header is checked. Several `Host` headers or one with illegal characters lead to 400.
- If there is a reverse proxy in front of it on the same machine, the public name belongs in `sjrws.allowed.hosts`.

### Limits

| Property | Default | Range | Meaning |
|---|---|---|---|
| `sjrws.max.entity.size` | `1048576` | from `0`, bytes | largest body of a request, above that 413 |
| `sjrws.max.header.size` | `32768` | `1024` to `1048576`, bytes | all headers of a request together |
| `sjrws.max.requests` | `64` | from `1` | requests processed at the same time. Further ones wait up to one second, then there is 503 with `Retry-After: 1` |
| `sjrws.max.suspended` | `64` | from `0` | requests that wait for their response without a thread, and event streams, together. Further ones get 503 with `Retry-After: 1`, `0` allows none. See [below](#waiting-requests-and-event-streams) |
| `sjrws.max.connections` | `256` | from `1` | open connections. Further ones are not accepted or are closed immediately |

| Property | Why this default | When to change it, and what it costs |
|---|---|---|
| `sjrws.max.entity.size` | One megabyte is enough for JSON and forms. The limit protects the memory: whoever reads a body as `String`, `byte[]` or object holds all of it in the heap | increase for uploads. In the worst case `sjrws.max.requests` × `sjrws.max.entity.size` bytes are in the heap at the same time, 64 MiB with the defaults. Objects made from a body need more than the body itself. Therefore read large uploads as `InputStream`. A form can have at most 1000 parameters, above that 400; whoever needs more reads the entity as `String` or `InputStream`. Lower on small devices, for example to `65536`. With `0` only empty bodies are allowed |
| `sjrws.max.header.size` | The headers are in memory before the application sees the request. 32 KiB are enough for cookies and tokens of usual size | increase if clients send large tokens or many cookies and get 431 (with the server of the JDK: connection closed without a response). Every connection can occupy that much memory, so consider it together with `sjrws.max.connections` |
| `sjrws.max.requests` | Every processed request needs a virtual thread and the memory for its body and its result. 64 keeps the load bounded, a quick rejection is better than a full heap | increase if clients get 503 with `Retry-After: 1` although processor and memory are free, for example because the requests wait a long time for a database. The heap must then be enough for more bodies at the same time (see `sjrws.max.entity.size`). Lower on a small device with `-Xmx32m`, for example to `16`, see [Resource usage](./resources#settings-for-small-devices) |
| `sjrws.max.suspended` | Waiting requests and event streams need no thread, but one connection each and memory. Without a limit any number of them could fill the memory | increase if many clients keep an event stream open at the same time or wait a long time for responses. Each one occupies one of the `sjrws.max.connections`, so increase that as well. `0` if the application uses neither `AsyncResponse` nor `CompletionStage` nor SSE |
| `sjrws.max.connections` | Every connection costs a socket and buffers of the web server. 256 leave room for unused keep-alive connections next to the processed and the waiting requests (64 + 64) | increase with many clients with keep-alive or many event streams. At least `sjrws.max.requests` + `sjrws.max.suspended`. The limit for open files of the process must match. Lower on small devices, for example to `32` |

**What happens to the rest of a rejected request:** If a client is still sending while the server has already rejected the request (for example with 413), the server reads the rest and discards it without storing it. This way the response reaches the client instead of being overtaken by a reset of the connection. Discarding ends after 64 MiB or after `sjrws.request.timeout`, then the connection is closed. Jetty, Netty and the servlet send the response first and discard afterwards. The server of the JDK cannot do that: it only responds when the client has finished sending or one of the two limits is reached. In the servlet whiteboard the time limit of the container applies instead of `sjrws.request.timeout`.

### Timeouts

All values are seconds.

| Property | Default | Range | Meaning |
|---|---|---|---|
| `sjrws.request.timeout` | `30` | `1` to `86400` | until a request with headers and body must be received completely. The server waits just as long each time for the client to take the next part of the response. After that it closes the connection. With Jetty, `sjrws.idle.timeout` applies to this. There is no limit for the response as a whole |
| `sjrws.idle.timeout` | `30` | `1` to `86400` | an unused connection stays open this long. At this interval a silent event stream gets a comment line |
| `sjrws.suspend.timeout` | `60` | `0` to `86400` | after that a waiting request without a timeout of its own gets 503, `0` for no limit |
| `sjrws.shutdown.timeout` | `5` | `0` to `3600` | running requests still get this long when stopping. New requests are rejected during this time. Waiting requests get 503 immediately, event streams are ended |

| Property | Why this default | When to change it, and what it costs |
|---|---|---|
| `sjrws.request.timeout` | protects against clients that deliberately send or read slowly and thus occupy connections and requests | increase if large uploads over slow lines do not finish in 30 seconds. Downloads may take longer as long as the client keeps reading. A slow client then holds its connection correspondingly longer |
| `sjrws.idle.timeout` | An unused connection occupies one of the `sjrws.max.connections`. 30 seconds cover clients that ask at short intervals | increase if clients ask less often and setting up a new connection is a nuisance, for example with TLS. Lower if connections are scarce |
| `sjrws.suspend.timeout` | An application that never resumes an `AsyncResponse` would hold request and connection forever | increase for long polling that may wait longer than one minute, or set `AsyncResponse.setTimeout` there. With `0` nobody detects forgotten requests, they keep occupying their place in `sjrws.max.suspended` |
| `sjrws.shutdown.timeout` | Five seconds are enough for usual requests and keep stopping short | increase if requests run longer and must not be aborted. Stopping the whiteboard, every change of the configuration and unregistering a service then wait up to this long, stopping as a whole at most twice as long, see [Dynamics](./dynamics) |

Differences per transport are listed under [Custom transports](./transport#differences-between-the-supplied-transports).

### Security

| Property | Default | Range | Meaning |
|---|---|---|---|
| `sjrws.security.headers` | `true` | `true`, `false` | sets headers that the application has not set itself |
| `sjrws.tls.*` | off | | see [TLS](#tls) |

The headers set are `X-Content-Type-Options: nosniff`, `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`, `Referrer-Policy: no-referrer` and, with TLS, `Strict-Transport-Security: max-age=31536000`. `Cache-Control: no-store` is added if the response has neither `ETag` nor `Last-Modified` nor `Expires`.

| Property | Why this default | When to change it, and what it costs |
|---|---|---|
| `sjrws.security.headers` | The headers prevent a browser from misinterpreting, embedding or storing responses. Responses can contain personal data | the application sets individual headers itself, then its value stays. Set to `false` only if a proxy in front sets all headers. Otherwise the protection is missing in every response |

### Only certain transports

| Property | Default | Range | Meaning |
|---|---|---|---|
| `sjrws.netty.threads` | `2`, `1` with one processor | `1` to `1024` | only `server.netty` in the whiteboard: number of I/O threads |
| `sjrws.session.shared` | `false` | `true`, `false` | only `server.servlet` in the whiteboard: all applications share one servlet context and the [sessions](./osgi#sessions) |
| `osgi.http.whiteboard.*` | none | | only `server.servlet` in the whiteboard: are passed on to the servlets and contexts, for example `osgi.http.whiteboard.target`. The filter in `osgi.http.whiteboard.target` also selects the `HttpServiceRuntime` whose addresses are in `osgi.jakartars.endpoint` |

| Property | Why this default | When to change it, and what it costs |
|---|---|---|
| `sjrws.netty.threads` | Two are enough because the requests run in virtual threads and the I/O threads only pass data on. In the load measurement the second one raised uploads and event streams by more than half, four added little to most cases | `1` saves a platform thread with its stack; increase for very many event streams |
| `sjrws.session.shared` | Separate contexts separate the sessions of the applications, as the specification requires | only if several applications have to share a login by session. A vulnerability in one application then affects the sessions of all |
| `osgi.http.whiteboard.*` | Without a value the servlets are in every servlet whiteboard of the framework | `osgi.http.whiteboard.target` if there are several and the applications should be reachable in only one. `osgi.http.whiteboard.context.select` puts all applications into an existing context, they then share the sessions as with `sjrws.session.shared` |

A changed `osgi.http.whiteboard.*` property takes effect immediately, like every setting of the server: the servlets are registered again with the new properties, running requests get `sjrws.shutdown.timeout`.

If the filter in `osgi.http.whiteboard.target` matches no `HttpServiceRuntime` with an address, the whiteboard does not start: there is no `JakartarsServiceRuntime`, and the log contains a `WARNING` once. As soon as a matching `HttpServiceRuntime` appears, it starts without further action. If the addresses of the selected `HttpServiceRuntime` change, if one is added or one goes away, the server of the whiteboard restarts and publishes the new addresses. If the selected `HttpServiceRuntime` have different context paths, only the addresses with the path of the first one are in `osgi.jakartars.endpoint`, along with a `WARNING`.

### What applies in which variant

| Property | own server in the whiteboard | servlet whiteboard and `RestServlet` | `SeBootstrap` |
|---|---|---|---|
| `sjrws.host`, `sjrws.port` | yes | no, the container decides | via `host(...)` and `port(...)` |
| `sjrws.context.path` | yes | yes in the servlet whiteboard, behind the path of the container. `RestServlet`: the mapping of the servlet | via `rootPath(...)`, no effect as a `property` |
| `sjrws.allowed.hosts` | yes | only if set | yes |
| `sjrws.max.entity.size`, `sjrws.max.requests`, `sjrws.max.suspended`, `sjrws.suspend.timeout`, `sjrws.security.headers` | yes | yes | yes |
| `sjrws.max.header.size`, `sjrws.max.connections`, `sjrws.request.timeout` | yes | no, the container decides | yes |
| `sjrws.idle.timeout` | yes | only the interval of the comment lines in event streams | yes |
| `sjrws.shutdown.timeout` | yes | yes | yes, `stop()` waits this long for running requests |
| `sjrws.tls.*` | yes | no, the container decides. Rejected in the servlet whiteboard: the whiteboard does not start and names the properties in a `WARNING` | via `protocol("HTTPS")`, `sslContext(...)` and `sslClientAuthentication(...)`. `sjrws.tls.*` is rejected with an `IllegalArgumentException` |
| `sjrws.netty.threads` | yes, with `server.netty` | | no |

In a servlet container the container decides on address, connections, timeouts, the size of the headers and TLS. When `sjrws.max.requests` is reached, its threads do not wait one second but get 503 immediately, unless the container processes requests in virtual threads. In the servlet whiteboard of OSGi, `server.servlet` registers a servlet with the pattern `/*` in the default context, which answers requests without a matching application with 404, and a separate context per application. With `sjrws.context.path` this servlet is also in a context of its own under this path: SJRWS then occupies only paths below it, and servlets of others in the same container, even one with the pattern `/*`, keep all the rest. Without `sjrws.context.path` it competes with such a servlet for `/*`, and according to the rules of the servlet whiteboard the service with the higher ranking wins, with equal ranking the older one. The names of the servlets and contexts start with `sjrws.` and are unique per whiteboard.

### Limit per application {#limit-per-application}

`sjrws.max.requests` applies to the whole server. An application with slow requests can therefore occupy all places, and the other applications get 503. A limit of its own for this application helps against that:

| Name | Default | Allowed | Meaning |
|---|---|---|---|
| `sjrws.application.max.requests` | no limit of its own | from `1` | this many requests of this application are processed at the same time. Further ones get 503 with `Retry-After: 1` immediately |

- **Where it is set:** in `Application.getProperties()`, in OSGi also as a service property of the application. It is not a setting of the server.
- **What counts:** as with `sjrws.max.requests`, a request as long as a thread is working for it. Waiting requests and event streams no longer count as soon as their method has returned.
- **No waiting:** Unlike at the limit of the server, a request does not wait one second for a place here, because meanwhile it would occupy a place of the server.
- **In addition, not instead:** The limit of the server still applies. A value below `sjrws.max.requests` makes sense.
- **Invalid value:** The application does not start, in OSGi it is listed with the cause among the failed applications. A typo should not lift the limit unnoticed.
- **In the log:** When the limit is reached for the first time, a warning with the path of the application is logged once.

::: warning Default application of the whiteboard
The default application `.default`, to which all resources without `osgi.jakartars.application.select` belong, has no service properties of its own. For it the limit can therefore not be set in the configuration of the whiteboard.

As a way out, you register an application of your own under the name `.default`. It replaces the one of the whiteboard and carries the limit as a service property:

```java
@Component(service = Application.class, property = "sjrws.application.max.requests:Integer=16")
@JakartarsName(".default")
@JakartarsApplicationBase("/")
public class DefaultApplication extends Application {
}
```

The resources and extensions stay as they are. What applies when replacing the default application is described under [The default application](./osgi#the-default-application).
:::

### Waiting requests and event streams

A request with `@Suspended AsyncResponse`, a method that returns a `CompletionStage`, and an event stream (SSE) need no thread as long as they wait. They therefore do not count towards `sjrws.max.requests` as soon as their method has returned. A few clients that wait a long time thus do not hold up the other requests. So that any number of them does not fill the memory, they have a limit of their own with `sjrws.max.suspended`. When it is reached, the method is not called, the client gets 503 with `Retry-After: 1`, and the log contains this once as a `WARNING`. So at most `sjrws.max.requests` + `sjrws.max.suspended` requests are open at the same time.

An application that never resumes an `AsyncResponse` or never completes a `CompletionStage` would hold request and connection forever. After `sjrws.suspend.timeout` seconds the client therefore gets 503, and the log contains a `WARNING` with the method. A `TimeoutHandler` is asked as with every timeout. If the application sets a timeout of its own with `AsyncResponse.setTimeout`, only that one applies, including `setTimeout(0, …)` for none. There is no timeout for event streams.

If an application writes its event stream itself by resuming an `AsyncResponse` with a `StreamingOutput` and the type `text/event-stream`, every `flush()` reaches the client immediately. Such a stream does not end by itself. If its service is unregistered, its application removed or the server stopped, the next `write` or `flush` therefore fails with an `IOException`, just as an `SseEventSink` is closed then. A stream that is not writing anything at the moment only notices it with the next write. A `StreamingOutput` with another type counts as an ordinary response and gets `sjrws.shutdown.timeout`.

Every event that an application sends with `SseEventSink.send` also reaches the client immediately, and the returned `CompletionStage` is completed only after that. Only events that are already waiting while the client is still taking the previous one, for example with an `SseBroadcaster` with a slow client, go out together with one `flush`, up to 8 KiB each time. An event that has not been sent yet is never waited for.

If the client closes the connection while its request is waiting, the request is ended: `ConnectionCallback` and `CompletionCallback` are called, `resume` returns `false` after that, and everything the request held is released. An event stream is closed, `SseEventSink.isClosed()` returns `true`. Only `server.netty` notices this immediately. The server of the JDK, Jetty and the usual servlet containers do not read a connection while its request is being processed, and only learn of it when writing. There a waiting request ends with its timeout at the latest, and into an event stream without events SJRWS writes a comment line every `sjrws.idle.timeout` seconds, which clients ignore. If that fails, the stream is ended.

### Without OSGi

```java
SeBootstrap.Configuration configuration = SeBootstrap.Configuration.builder()
		.host("0.0.0.0").port(8080).rootPath("api")
		.property("sjrws.max.entity.size", 10_000_000)
		.build();
SeBootstrap.start(App.class, configuration);
```

Address, port, path and TLS come from the methods of the Jakarta API. Read as a `property` are `sjrws.max.entity.size`, `sjrws.max.header.size`, `sjrws.max.requests`, `sjrws.max.suspended`, `sjrws.suspend.timeout`, `sjrws.max.connections`, `sjrws.request.timeout`, `sjrws.idle.timeout`, `sjrws.shutdown.timeout`, `sjrws.allowed.hosts` and `sjrws.security.headers`. Other names have no effect here, not even `sjrws.host`, `sjrws.port`, `sjrws.context.path` and `sjrws.netty.threads`. A `sjrws.tls.*` property is rejected so that nobody believes TLS is switched on: here only `protocol("HTTPS")` switches TLS on, with `sslContext(...)` and `sslClientAuthentication(...)`. Without a value the port is `8080`, with `protocol("HTTPS")` it is `8443`.

A `RestServlet` in a servlet container reads the same names from its init parameters and from `Application.getProperties()`, see [Getting started](./getting-started#servlet-container).

### With OSGi

The same names are in the configuration with the PID `org.gecko.sjrws.whiteboard`, see [Whiteboard](./osgi) and the examples under [Operations](./operations#variants).

- Properties whose name does not start with `sjrws.`, `.`, `service.` or `component.` are published by the whiteboard as service properties on the `JakartarsServiceRuntime`. With them `osgi.jakartars.whiteboard.target` selects a whiteboard. The `sjrws.*` properties are never published, because they can contain passwords and every bundle can read service properties.
- If only these published properties change, the server keeps running. Every change to `sjrws.*` restarts it.

## TLS

The settings are the same for server and client, only the prefix differs: `sjrws.tls.` for the server and `sjrws.client.tls.` for the client. They are read by `org.gecko.sjrws.spi.TlsOptions` in the bundle `common`. Examples and the access to client certificates are described under [TLS](./tls).

| Property | Default | Range | Meaning |
|---|---|---|---|
| `keystore` | none | path | key and certificate. Switches TLS on for the server |
| `keystore.type` | `PKCS12` | type of a `KeyStore` | format of the file |
| `keystore.password` | none | | password of the key store and of the key |
| `keystore.password.file` | none | path | file that contains only the password. Takes precedence over `keystore.password` |
| `truststore` | certificate authorities of the JDK | path | who is trusted |
| `truststore.type` | `PKCS12` | type of a `KeyStore` | format of the file |
| `truststore.password`, `truststore.password.file` | none | | as for the key store |
| `client.auth` | `none` | `none`, `optional`, `mandatory` | server only: clients identify themselves with a certificate. Needs `truststore` |
| `protocols` | `TLSv1.3,TLSv1.2` | list of these two | allowed versions |
| `ciphers` | those of the JDK | list | allowed cipher suites |

| Property | Why this default | When to change it, and what it costs |
|---|---|---|
| `keystore` | Without a key there is no TLS. The server then speaks HTTP | set as soon as the server does not listen only on loopback and no proxy takes over TLS. For the client only for a client certificate |
| `keystore.type`, `truststore.type` | PKCS12 is the default format of the JDK | `JKS` for old files |
| `keystore.password`, `truststore.password` | | only for tests. The configuration is often stored readable |
| `keystore.password.file`, `truststore.password.file` | | in operations: the file gets access rights of its own, and the password is not in the configuration. Spaces and line ends at the edges are removed |
| `truststore` | The client thereby trusts usual public certificates | Client: for a certificate authority of your own or a self-issued certificate. Server: needed for `client.auth`, with the certificates of the allowed clients or their certificate authority |
| `client.auth` | Most servers authenticate users in another way | `mandatory` if only known devices may have access. `optional` if the application decides itself. Without `truststore` the server does not start, otherwise any certificate of a public certificate authority would be enough |
| `protocols` | Older versions are insecure | restrict to `TLSv1.3` if all clients support it. Other values are rejected |
| `ciphers` | The selection of the JDK is up to date and is maintained with it | only for a requirement from outside. A list that is too narrow excludes clients. The server always prefers its own order |

What happens in case of errors:

| Situation | Consequence |
|---|---|
| a `sjrws.tls.*` property is set, but `sjrws.tls.keystore` is missing | `A server needs a key store: sjrws.tls.keystore`, the server does not start |
| `client.auth` without `truststore` | message with the reason, the server does not start |
| store or password file not readable, wrong format or password | The message names the affected property. There is no unencrypted connection as a substitute |
| another version in `protocols` | `Only these protocols are secure: [TLSv1.3, TLSv1.2]` |

The passwords do not stay in the memory of the server after loading.

## Client {#client}

The names are constants in `org.gecko.sjrws.client.transport.ClientOptions` in the bundle `client`.

| Property | Default | Range | Meaning |
|---|---|---|---|
| `sjrws.client.connect.timeout` | `10000` | `0` to `2147483647`, milliseconds | time for setting up the connection, `0` for no limit |
| `sjrws.client.read.timeout` | `30000` | `0` to `2147483647`, milliseconds | until the headers of the response, after that for every single wait for data of the body. `0` for no limit |
| `sjrws.client.min.data.rate` | `256` | `0` to `2147483647`, bytes per second | the body of a response must deliver at least this much, `0` for no limit. Does not apply to event streams which the request asked for |
| `sjrws.client.total.timeout` | `0` | `0` to `2147483647`, milliseconds | from sending until the body is read completely, `0` for no limit. For an event stream only until its headers |
| `sjrws.client.max.entity.size` | `8388608` | `0` to `2147483647`, bytes | largest body of a response that the client collects in memory |
| `sjrws.client.proxy` | none | `host:port` | HTTP proxy |
| `sjrws.client.transport` | see [Transports](#transports) | `jdk`, `apache`, `jetty`, `netty` or the name of a custom one | which transport is used |
| `sjrws.client.shutdown.timeout` | `5` | `0` to `3600`, seconds | only for configured clients in OSGi: unregistering an extension and replacing a client wait this long for running calls |
| `sjrws.client.tls.*` | JDK | | see [TLS](#tls) |

| Property | Why this default | When to change it, and what it costs |
|---|---|---|
| `sjrws.client.connect.timeout` | A server that cannot be reached should not hold up the caller for minutes | lower in the local network so that failures are noticed quickly. Increase over mobile networks. With `0` SJRWS sets no limit |
| `sjrws.client.read.timeout` | A server that does not respond should not hold a thread and a connection forever | increase if the server computes longer for a response. In case of an error the caller waits correspondingly longer |
| `sjrws.client.min.data.rate` | The read timeout only limits every single wait. A server that sends one byte every few seconds would otherwise keep the call open for any length of time | lower or `0` for streams that deliberately deliver a few bytes only rarely. Then only `sjrws.client.total.timeout` still protects |
| `sjrws.client.total.timeout` | not set, because it would also end large downloads that make progress | set if a call has a fixed deadline. Responses that arrive slowly but steadily are then aborted as well |
| `sjrws.client.max.entity.size` | A server can send more than fits into the heap. 8 MiB are enough for usual responses | increase for large responses that are read as `String`, `byte[]` or object. Every call that runs at the same time needs this much heap. Better read as `InputStream`, that has no limit. Lower on small devices |
| `sjrws.client.proxy` | Without a value the client connects directly to the server | set if the server is only reachable via a proxy. A wrong value is rejected with `sjrws.client.proxy is not a host with a port` |
| `sjrws.client.transport` | `jdk` needs no further libraries | set if several transports are installed and `jdk` is not the one meant. If the named one is missing, the client does not work |
| `sjrws.client.shutdown.timeout` | Running calls should end with the extensions they started with. Five seconds keep unregistering short | increase if calls run longer. Unregistering an extension and a changed configuration wait up to this long per client |

```java
Client client = ClientBuilder.newBuilder()
		.connectTimeout(2, TimeUnit.SECONDS)
		.property("sjrws.client.proxy", "proxy.example.com:3128")
		.build();
```

Values from the methods of the builder take precedence. The client follows no redirects and stores no cookies.

In OSGi two properties without a prefix are added for a configured client, see [Clients and client binding](./osgi-client):

| Property | Default | Meaning |
|---|---|---|
| `name` | the part of the PID after `~` | name of the client, is on its services as `osgi.jakartars.client.name` |
| `extension.filters` | none | one or more filters for extensions. The client only exists as long as there is an extension for every filter. An invalid filter makes the configuration invalid |

The default client `.default` is not configurable. All other properties of a client configuration whose name does not start with `sjrws.`, `.`, `service.` or `component.` are on `Client` and `ClientBuilder` as service properties.

### Limits for responses

A server can send more than fits into memory, or never finish. Therefore the following applies:

- `sjrws.client.max.entity.size` limits everything the client collects itself: `readEntity(String.class)`, `byte[]`, JSON and every other type, as well as `bufferEntity()`. If the body is larger, there is a `ProcessingException`, and the connection is closed. If the server already announces more with `Content-Length`, none of it is read. If an interceptor unpacks the body, the unpacked size is limited in the same way. What the application reads itself as `InputStream` or `Reader` has no limit.
- If a call such as `get(String.class)` throws a `WebApplicationException` because of the status, its response contains at most the first 64 KiB of the body, and only what arrives within the read timeout. The rest is discarded.
- The read timeout only limits every single wait. Against a server that sends one byte every few seconds and thus keeps the call open, there is `sjrws.client.min.data.rate`: if the body delivers fewer than this many bytes per second, the call is ended with a `ProcessingException`. Only the time in which the client waits for the server is counted, and only once this waiting time exceeds the read timeout (30 seconds without a read timeout). A large download that makes progress therefore runs for any length of time, and an application that itself reads slowly is not ended. Whoever reads a stream that deliberately delivers a few bytes only rarely sets the value to `0` or asks for Server-Sent Events: without `Accept: text/event-stream` in the request the limit also applies to a response which calls itself an event stream.
- Until the headers of the response arrive, the read timeout limits everything together: finding and opening the connection, sending the entity and the work of the server. Raise it for uploads which take longer.
- `sjrws.client.total.timeout` additionally limits the total duration. It is not set by default because it would also end large downloads.
- A response with several different `Content-Length` values is rejected.
- Method and header names of a request must be tokens according to RFC 9110, header values must not contain control characters or characters beyond ISO-8859-1. The transport `jdk` only accepts ASCII characters, `apache` none from U+0080 to U+009F. Otherwise the request is not sent.
- The client sets `Host`, `Connection`, `Content-Length`, `Transfer-Encoding`, `Expect` and `Upgrade` itself. Values of the application for them are not sent. For `Host`, `Expect` and `Upgrade` there is one warning each in the log.

A response holds its connection until its body is read or it is closed. Therefore every response belongs in a `try`-with-resources. If the application forgets that, the client cleans up the connection as soon as the garbage collector has discarded the response, at the latest on `Client.close()`.

Calls one after another use the same connection. For that the response must be read to its end, and a parser stops after the value, for example after the last bracket of a JSON document. The client therefore reads on by itself after the value to the end of the entity, at most 8 KiB; if more comes, the connection is closed as before. If a response is closed unread, it takes the rest along if the entity has a `Content-Length` of up to 8 KiB and has already arrived. It does not wait in doing so: what is still on its way costs the connection. Whoever needs only the status reads the entity anyway or has the server send none.

For the end of an entity the client waits for the server. A server that writes the end of a response without `Content-Length` separately from it and does not set `TCP_NODELAY` holds it back by around 40 ms; this affects every client that reads a response completely. The servers of SJRWS set `TCP_NODELAY`.

For entities that are sent as a stream (`InputStream`, `StreamingOutput`, `File`), the client uses virtual threads of its own. An executor passed with `executorService(...)` is only used for the asynchronous calls of the application, so it may be as small as you like.

If a request fails, the message of the `ProcessingException` says the same thing with every transport: what happened, whether the request can have reached the server and what to check. The exception of the HTTP client is the cause (`getCause()`). The messages and what to do are listed under [Operations](./operations#messages-of-the-client).

An `SseEventSource` reports errors via `onError`. On `503` with `Retry-After` it waits as long as requested, at most one hour, and after that again with the configured interval. A line `retry` in the stream changes this interval, to at least 100 milliseconds and at most one hour. When the client is closed, its sources end. When it connects again, it sends the id of the last event. An id with a control character cannot be sent, and with the transport `jdk` neither can one with characters that are not ASCII, with `apache` neither can many of them: the source then connects without it and logs a warning, because events can be missing.

### Transports

Just like the server, the client needs a transport. Each one is a bundle of its own:

| Module | Name | When | Further libraries |
|---|---|---|---|
| `client.jdk` | `jdk` | the normal case, also HTTP/2 | none |
| `client.apache` | `apache` | needs no thread of its own, the caller sends and reads itself | Apache HttpClient 5 (included in OSGi) and SLF4J |
| `client.jetty` | `jetty` | Jetty is already present | Jetty Client, in OSGi additionally the bundles `jetty-compression-common` and `jetty-compression-gzip` |
| `client.netty` | `netty` | Netty is already present | Netty |

If an application calls often, with large bodies or on a small device, take `apache`, see [the measurements under load](./resources#the-client-under-load).

All except `jdk` speak only HTTP/1.1. `jdk` speaks HTTP/2 only with TLS.

What a single call costs the caller depends mainly on the transport: on how often the work for a call changes the thread. Measured on December 27, 2026 on a notebook (Java 25, one caller, calls one after another to a server on the same device, median of three runs); the ratios count, not the absolute values:

| Transport | Processor time per `GET` with a small response | per `POST` with 1 KiB there and back | Median of the duration (`GET` / `POST`) | Thread switches per call |
|---|---|---|---|---|
| `jdk` | 119 µs | 133 µs | 80 / 94 µs | 9 |
| `apache` | 13 µs | 16 µs | 24 / 34 µs | 1, from a virtual thread 4 |
| `jetty` | 84 µs | 101 µs | 68 / 80 µs | 7 |
| `netty` | 40 µs | 41 µs | 56 / 47 µs | 4 to 6 |
| for comparison `java.net.http.HttpClient` without SJRWS | 92 to 109 µs | 121 to 123 µs | 74 to 81 / 88 to 91 µs | 9 |
| for comparison `HttpURLConnection` without SJRWS | 19 µs | 21 µs | 38 / 39 µs | 1 |

So the effort of `jdk` lies in the HTTP client of the JDK itself: it distributes every call to its selector thread and several tasks in further threads, and SJRWS adds around one tenth to that. Where many single calls run one after another and the processor time counts, `netty` needs about one third of it. With `apache` the thread of the caller handles the call itself, as with `HttpURLConnection`: it sleeps once per call until the response is there, and no other thread has to be woken for that. It can be interrupted nevertheless, the connection is then closed, and a virtual thread monitors the read timeout for all calls together. If a virtual thread makes the call, there are four switches, because the JDK handles its waiting for a socket via threads of its own. From a virtual thread a `GET` therefore costs 59 µs. Where many single calls run one after another, `apache` is thus the most economical transport, it needs around one tenth of `jdk`. With 16 concurrent callers `apache` and `netty` need 13 and 14 µs per `GET`, `jetty` 23 and `jdk` 29 µs.

If the caller does not run on cores of its own but with a processor quota as in a container (two cores, cores not pinned, otherwise as above), every call takes longer, and the order stays: a `POST` with 1 KiB costs 76 µs of processor time at a duration of 134 µs with `apache`, 102 and 122 µs with `netty`, 172 and 130 µs with `jetty`, 319 and 245 µs with `jdk`, 61 and 145 µs with `HttpURLConnection`.

With larger entities the order stays. All transports send an entity that is in memory in one piece, and a response with a known length of up to 256 KiB is read into a single array. Measured on December 27, 2026 as above, a `POST` with a JSON document there and back:

| Transport | 20 KB: calls per second | Processor time | Allocation | 200 KB: calls per second | Processor time | Allocation |
|---|---:|---:|---:|---:|---:|---:|
| `jdk` | 6,700 | 189 µs | 143 KB | 1,070 | 1,030 µs | 1,211 KB |
| `apache` | 12,500 | 41 µs | 89 KB | 1,740 | 405 µs | 793 KB |
| `jetty` | 6,400 | 147 µs | 91 KB | 1,080 | 799 µs | 799 KB |
| `netty` | 7,100 | 150 µs | 109 KB | 1,160 | 828 µs | 994 KB |
| for comparison `HttpURLConnection` without SJRWS | 11,800 | 50 µs | 129 KB | 1,460 | 398 µs | 1,009 KB |

If a virtual thread makes the call, a `POST` with 1 KiB costs 89 µs of processor time with `apache` and 72 µs with `HttpURLConnection`, and the runs vary by one third. Whoever makes a few calls one after another and has to save processor time therefore calls from a platform thread.

Whoever reads Server-Sent Events also saves with `apache`: a stream with 1000 events costs the client 3.1 ms of processor time, with `jdk` 11.4 ms.

The transports differ when a foreign server rejects an upload early and resets the connection: `apache` and `netty` deliver the status of the response anyway, `jdk` and `jetty` then often report only an I/O error, because their libraries discard the response as soon as sending fails. Against servers of SJRWS this does not occur within the limits above. Where large uploads go to foreign servers and the status is important, `apache` or `netty` is the better choice.

If the application supplies an entity as a stream and it does not come, the read timeout ends the call with `apache` and `jetty`. `jdk` and `netty` read the entity in the thread of the caller and wait until it comes or the caller is interrupted.

If a server sends further data after its response, all transports close the connection instead of holding the data for the next response. With TLS, `apache` notices this only if the data arrived together with the response.

- If only one transport is there, it is used. With several, `jdk` applies if nothing else is configured.
- If the configured transport is missing, the client does not work, and the message names the available ones. It does not silently fall back to another one.

## Components and PIDs

In OSGi, SJRWS consists of components for Declarative Services. The name of a component is its class name, so you can find it with `scr:info`.

| Component | Bundle | PID | Configuration | Needs |
|---|---|---|---|---|
| `org.gecko.sjrws.whiteboard.Whiteboard` | `whiteboard` | `org.gecko.sjrws.whiteboard` | required (`REQUIRE`), may be empty | a `ServerTransport`, the `RuntimeDelegate` from `common` |
| `org.gecko.sjrws.client.osgi.ClientConfiguration` | `client` | factory PID `org.gecko.sjrws.client` | required (`REQUIRE`), one client per configuration | `ClientWhiteboard` |
| `org.gecko.sjrws.client.osgi.ClientWhiteboard` | `client` | none | none | the `RuntimeDelegate`. Registers `ClientBuilder`, `Client` and `JakartarsClientRuntime` |
| `org.gecko.sjrws.server.servlet.WhiteboardTransports` | `server.servlet` | none | none | at least one `HttpServiceRuntime` |
| the transports in `server.jdk`, `server.jetty`, `server.netty`, `client.jdk`, `client.apache`, `client.jetty`, `client.netty` | | none | none | |
| the features in `json.b`, `json.nano` and `inject` | | none | none | |

Why the configuration is required: this way no port opens without being asked, and the server does not start first with defaults and then once more with the right values.

## Service Properties

What SJRWS reads on services:

| Property | On | Meaning |
|---|---|---|
| `osgi.jakartars.resource`, `osgi.jakartars.extension`, `osgi.jakartars.application.base` | services of the application | make a service a resource, extension or application (chapter 151) |
| `osgi.jakartars.name`, `osgi.jakartars.application.select`, `osgi.jakartars.extension.select`, `osgi.jakartars.whiteboard.target` | services of the application | name and selection according to chapter 151, see [Whiteboard](./osgi) |
| `osgi.jakartars.client.select` | extensions | filter for the clients the extension is bound to, see [Clients](./osgi-client) |
| `service.ranking` | all | decides with equal names, with several `ServerTransport` and for the order |
| `service.scope` | resources and extensions | `prototype`: one instance per request |
| `osgi.http.endpoint` | `HttpServiceRuntime` | addresses of the servlet container. `osgi.jakartars.endpoint` is derived from them. If no selected `HttpServiceRuntime` has an address with `://`, `osgi.jakartars.endpoint` is empty, the applications are served nevertheless |
| all properties | `HttpServiceRuntime` | the filter in `osgi.http.whiteboard.target` of the configuration is compared with them, for example `(id=demowb)` |

What SJRWS publishes:

| Property | On | Value |
|---|---|---|
| `osgi.jakartars.endpoint` | `JakartarsServiceRuntime` | `String[]` with the addresses of the whiteboard including `sjrws.context.path`, each ends with `/`. With `sjrws.host=0.0.0.0` it contains `localhost` and all addresses of the machine except loopback and link-local |
| `service.changecount` | `JakartarsServiceRuntime`, `JakartarsClientRuntime` | increases with every change of the DTO |
| properties of the configuration without `sjrws.` | `JakartarsServiceRuntime` | unchanged, see [With OSGi](#with-osgi) |
| `osgi.jakartars.client.name` | `Client`, `ClientBuilder` | name of the client, `.default` for the default client |
| `osgi.jakartars.client.factorypid` | `ClientBuilder` of the default client | `org.gecko.sjrws.client` |
| `osgi.jakartars.name` | features of the bundles `json.b`, `json.nano`, `inject` | `sjrws.json.b`, `sjrws.json.nano`, `sjrws.inject`. They apply to all applications, the JSON features also to all clients, with `service.ranking` `-1000`. An extension of your own with a higher ranking thus takes precedence |
| `sjrws.servlet.runtimes.changecount` | `ServerTransport` of `server.servlet` | increases when an `HttpServiceRuntime` comes, goes or changes its properties. The whiteboard then checks whether its addresses have changed |
| `osgi.http.whiteboard.servlet.pattern`, `.servlet.name`, `.servlet.asyncSupported`, `.context.name`, `.context.path`, `.context.select` | servlets and contexts of `server.servlet` | pattern `/*`, names of the form `sjrws.<Bundle-ID>.<Nummer>`, plus the `osgi.http.whiteboard.*` from the configuration |

In the configuration of an application, `osgi.jakartars.application.serviceProperties` contains the map with the service properties of its service, as chapter 151 requires.

Without OSGi, SJRWS loads `Feature` and `DynamicFeature` (server) and `Feature` (client) via the `ServiceLoader`. The property `jakarta.ws.rs.loadServices=false` in `Application.getProperties()` or on the `ClientBuilder` switches that off.

## Settings of the JDK server

The server of the JDK knows some limits only as a system property and reads them once per process. `server.jdk` sets them from the first configuration if they are not set yet:

| Property | System property of the JDK |
|---|---|
| `sjrws.request.timeout` | `sun.net.httpserver.maxReqTime` |
| `sjrws.idle.timeout` | `sun.net.httpserver.idleInterval` |
| `sjrws.max.connections` | `jdk.httpserver.maxConnections` and `sun.net.httpserver.maxIdleConnections` |
| `sjrws.max.header.size` | `sun.net.httpserver.maxReqHeaderSize` |
| none, always `true` | `sun.net.httpserver.nodelay` |

- A second server in the same process and every later change of the configuration run with the values of the first one. If a value differs, a warning is logged at startup that names it and the system property. Remedy: set the system properties when starting the JVM. Whoever needs several servers with different limits in one process takes Jetty or Netty.
- If something else in the process has used the server of the JDK before SJRWS, for example a Java agent for metrics, the limits come too late and have no effect. `server.jdk` checks this at startup with a request to itself on the loopback interface and logs a warning with the system properties to set. Until then it watches the time for the body of a request itself, but slow headers and the number of connections have no limit.
- The properties stay set after stopping, because the JDK does not read them again. This way the next server learns what really applies.
- `sun.net.httpserver.nodelay` sends small responses immediately instead of waiting for further data. A value that is set when the JVM starts stays.
- `sun.net.httpserver.maxIdleConnections` is the number of connections that may stay open between two requests. By itself the JDK allows 200 and closes every further one after its response, without telling the client with `Connection: close`: its next request on this connection fails. `server.jdk` therefore sets it to the value of `sjrws.max.connections`.
- The JDK itself limits the number of headers (`sun.net.httpserver.maxReqHeaders`), by default to 200. `server.jdk` sets it to 210, to notice whether its limits have an effect. There is no setting for that in SJRWS, on the other transports `sjrws.max.header.size` alone is the limit.
- `server.jdk` itself monitors the time for a client that does not take the response. It applies per server.

Temporary files for parameters of type `File` or `Path` are in the directory of the system property `java.io.tmpdir`, see [Security](./security).
