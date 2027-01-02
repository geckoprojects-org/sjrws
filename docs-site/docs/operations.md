# Operations

This page leads through operations in the order of the work: choose bundles, configure, check whether it runs, interpret messages, fix errors, go to production. It mentions settings only by name. Default values, ranges and reasons are only under [Configuration](./configuration), the behavior of the whiteboard under [Whiteboard](./osgi) and [Finding errors](./troubleshooting), TLS under [TLS](./tls). The texts of the log messages are quoted literally from the code, so that you can search for them.

## Prerequisites

For all variants in OSGi:

| What | Requirement of the bundles | For example |
|---|---|---|
| Java | 25 (`osgi.ee`) | |
| OSGi framework | `org.osgi.framework` 1.10 | `org.apache.felix.framework` 8.1 |
| Declarative Services | 1.5 (`osgi.extender=osgi.component`) | `org.apache.felix.scr` 2.2 with `org.osgi.service.component` 1.5 |
| ConfigurationAdmin | for the server and for named clients | `org.apache.felix.configadmin` 1.10 |
| Jakarta REST API | `jakarta.ws.rs` from 4.0, below 6 | `jakarta.ws.rs-api` 4.0.0. 5.0 additionally needs the CDI API as a bundle |
| Promises | `org.osgi.util.promise` 1.3, `org.osgi.util.function` 1.1 | the bundles of the same name |

The bundle `org.osgi.service.jakartars` 2.0.0 is **not** installed. `whiteboard` and `client` export the packages `org.osgi.service.jakartars.*` themselves, and the published API bundle cannot be resolved with Jakarta REST 4.

The OSGi tests of the project run with the framework property `org.osgi.framework.bootdelegation=sun.*,com.sun.*`.

## Variants {#variants}

All bundles are named `org.gecko.sjrws.<module>`, the groupId is `org.geckoprojects.sjrws`.

| Variant | Bundles of SJRWS | Further bundles |
|---|---|---|
| Own server with the JDK | `common`, `server`, `whiteboard`, `server.jdk` | none. Uses `com.sun.net.httpserver` of the JDK (module `jdk.httpserver`) |
| Own server with Jetty | `common`, `server`, `whiteboard`, `server.jetty` | Jetty 12.1: `jetty-server` with `jetty-http`, `jetty-io`, `jetty-util` |
| Own server with Netty | `common`, `server`, `whiteboard`, `server.netty` | Netty 4.2: `netty-codec-http` and what it needs. `io.netty.channel.epoll` is optional |
| Servlet Whiteboard | `common`, `server`, `whiteboard`, `server.servlet` | a Servlet Whiteboard 2.0 (`osgi.implementation=osgi.http`) with Servlet API 6.1, for example `org.apache.felix.http.jetty12` 2.0 with `org.apache.felix.http.servlet-api` 6.1 |
| Client only | `common`, `client` and a transport: `client.jdk`, `client.apache`, `client.jetty` or `client.netty` | per transport, see [Transports](./configuration#transports) |

In addition, as needed:

| Bundle | What for | Further bundles |
|---|---|---|
| `client` and a client transport | clients as a service next to the server | |
| `json.nano` | JSON for maps, lists and simple values | `nanojson` 1.10 |
| `json.b` | JSON for your own classes | `jakarta.json-api` 2.1, `jakarta.json.bind-api` 3.0 and an implementation, see [JSON](./json) |
| `inject` | [OSGi services with `@Inject`](./inject) | `jakarta.inject-api` 2.0 |
| `codec` | [EMF objects](./json#emf) | EMF and Fennec Codec |

In the test runs of the project, Jetty and Felix HTTP Jetty additionally need `org.apache.aries.spifly.dynamic.bundle`.

Exactly one `ServerTransport` is used. If several are installed, the one with the highest `service.ranking` wins, see [Whiteboard](./osgi#starting-the-server). In operations you therefore install only one.

### Own server

The same for `server.jdk`, `server.jetty` and `server.netty`. The configuration is mandatory, it may be empty.

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.host": "0.0.0.0",
    "sjrws.port:Integer": 8080
  }
}
```

Without OSGi, the module of the transport on the class path is enough:

```java
SeBootstrap.Configuration configuration = SeBootstrap.Configuration.builder()
		.host("0.0.0.0").port(8080)
		.build();
SeBootstrap.Instance server = SeBootstrap.start(App.class, configuration).toCompletableFuture().join();
Thread.currentThread().join();
```

With TLS, here with client certificates:

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.host": "0.0.0.0",
    "sjrws.port:Integer": 8443,
    "sjrws.tls.keystore": "/etc/sjrws/server.p12",
    "sjrws.tls.keystore.password.file": "/etc/sjrws/password",
    "sjrws.tls.truststore": "/etc/sjrws/clients.p12",
    "sjrws.tls.truststore.password.file": "/etc/sjrws/password",
    "sjrws.tls.client.auth": "mandatory"
  }
}
```

### Servlet Whiteboard

Address, port and TLS belong to the servlet container, here Apache Felix HTTP. `sjrws.host` and `sjrws.port` have no effect. With a `sjrws.tls.*` property the whiteboard does not start, so that nobody believes TLS or client certificates to be switched on that the container does not require. TLS and client certificates are configured in the container, with Apache Felix HTTP using `org.apache.felix.https.*`. The application reads the checked certificate as usual from `HttpServletRequest.getAttribute("jakarta.servlet.request.X509Certificate")`.

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.context.path": "rest"
  }
}
```

The address is built from `osgi.http.endpoint` of the `HttpServiceRuntime` and `sjrws.context.path`. If the container publishes no address, for example because the computer has no network other than loopback (Apache Felix HTTP names no loopback addresses), it serves the applications anyway: `osgi.jakartars.endpoint` is then empty and is filled as soon as there is an address. As long as there is no `HttpServiceRuntime` at all, there is no `JakartarsServiceRuntime`. SJRWS learns the path in front of the applications (with Apache Felix HTTP `org.apache.felix.http.context_path`, plus the path of a foreign context selected with `osgi.http.whiteboard.context.select`) from the container itself, as soon as the container accepts the first servlet. It is therefore correct even without a published address. If there are several Servlet Whiteboards, the servlets are in all of them without further settings, and `osgi.jakartars.endpoint` names the addresses of all. `osgi.http.whiteboard.target` in the same configuration selects one or more, and only their addresses are published. If the filter matches none, the whiteboard starts only when a matching one appears. The filter applies to the service properties of the `HttpServiceRuntime`, with Apache Felix HTTP `id` is the value of `org.apache.felix.http.runtime.init.id`:

```json
{
  "org.gecko.sjrws.whiteboard": {
    "sjrws.context.path": "rest",
    "osgi.http.whiteboard.target": "(id=demowb)"
  }
}
```

Without OSGi, you enter `RestServlet` in the `web.xml`, see [Getting started](./getting-started#servlet-container). Settings are init parameters there:

```xml
<init-param>
  <param-name>sjrws.max.entity.size</param-name>
  <param-value>65536</param-value>
</init-param>
```

### Client only

The default client `.default` needs no configuration and no ConfigurationAdmin. It is there as soon as a transport is installed. Every further client is a configuration of the factory PID:

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.client~broker": {
    "sjrws.client.read.timeout:Integer": 5000,
    "sjrws.client.tls.truststore": "/etc/sjrws/broker.p12",
    "sjrws.client.tls.truststore.password.file": "/etc/sjrws/password"
  }
}
```

```java
@Reference(target = "(osgi.jakartars.client.name=broker)")
private Client client;
```

Without OSGi:

```java
Client client = ClientBuilder.newBuilder()
		.readTimeout(5, TimeUnit.SECONDS)
		.property("sjrws.client.tls.truststore", "/etc/sjrws/broker.p12")
		.property("sjrws.client.tls.truststore.password.file", "/etc/sjrws/password")
		.build();
```

More on this under [Clients and client binding](./osgi-client).

## Features {#features}

For every variant there is a feature file according to the OSGi specification "Feature Service", as installed by the [OSGi Feature Launcher](https://github.com/eclipse-osgi-technology/feature-launcher). The build publishes them as artifacts of the module `org.gecko.sjrws.features` with the type `json`:

| Classifier | Content | Also needs |
|---|---|---|
| `servlet-whiteboard` | whiteboard on an existing Servlet Whiteboard | Declarative Services, a Servlet Whiteboard with Servlet API 6 |
| `server-jdk` | whiteboard with its own server on the JDK | Declarative Services |
| `client` | only the client with the HTTP client of the JDK | Declarative Services |
| `json-nano` | small JSON for server and client, as an add-on | one of the other features |
| `inject` | OSGi services with `@Inject`, as an add-on | a feature with a whiteboard |
| `launch-jdk` | everything for starting: `server-jdk`, `json-nano`, Declarative Services and Configuration Admin of Apache Felix | only a framework |

The coordinates are `org.geckoprojects.sjrws:org.gecko.sjrws.features:json:<classifier>:<version>`. Every file names the bundles of SJRWS in the version of the build and the libraries that only SJRWS needs (`jakarta.ws.rs-api`, `org.osgi.util.promise`, `org.osgi.util.function`). Declarative Services, Configuration Admin and the HTTP service belong to the environment and are not contained in the features above, which is why they are marked as not complete (`"complete": false`). The configuration is added as in the examples above.

The exception is `launch-jdk`: it is complete and brings the configuration for port 8080 with it. With it, the Feature Launcher starts SJRWS without further ingredients; only the launcher and a framework are on the class path:

```
java -cp all.maven.jar:org.apache.felix.framework.jar \
  org.eclipse.osgi.technology.featurelauncher.launch.cli.pico.FeatureLauncherCli \
  -f launch-jdk.json -a file:///path/to/maven-repository
```

After that, `http://localhost:8080/` answers with 404 until an application or resource is registered. If you build your own feature from the others, you also need, for Declarative Services of Apache Felix, its dependencies as bundles (`org.osgi.service.component`, `org.osgi.service.log`, `org.osgi.util.promise`, `org.osgi.util.function`) and, for configurations in the feature, the Configuration Admin. If any of that is missing, the launcher reports no error: the bundles are installed, but Declarative Services does not start, and SJRWS writes not a single line. Without Configuration Admin, the launcher aborts after five seconds because it cannot create the configuration.

## Is it running?

SJRWS writes through `System.Logger`. Without further setup this ends up in `java.util.logging`, where `ERROR` is called `SEVERE` and `DEBUG` is called `FINE`. The names of the loggers are the class names and start with `org.gecko.sjrws`.

**1. The line at startup.** The whiteboard reports its addresses with `INFO`:

```
The whiteboard is available at http://localhost:8080/
It can only be reached from this computer or container. For access from the network, set sjrws.host=0.0.0.0
```

The second line appears only if an own server listens on loopback. In the Servlet Whiteboard, the first line contains the address of the container with `sjrws.context.path`. Without OSGi there is no line, there `server.configuration().port()` returns the port.

**2. The service `JakartarsServiceRuntime`.** It exists only when the server runs. Its property `osgi.jakartars.endpoint` contains the addresses as `String[]`. With `sjrws.port=0`, the chosen port is there.

```java
@Reference
void setRuntime(JakartarsServiceRuntime runtime, Map<String, Object> properties) {
	String[] endpoints = (String[]) properties.get("osgi.jakartars.endpoint");
}
```

**3. The DTO.** `runtime.getRuntimeDTO()` shows what can be reached and what cannot:

| Field | Content |
|---|---|
| `defaultApplication`, `applicationDTOs` | running applications with their resources and extensions |
| `failedApplicationDTOs`, `failedResourceDTOs`, `failedExtensionDTOs` | what is not used, with `failureReason` and, with SJRWS, with a text, see [Reading errors in the program](./troubleshooting#reading-errors-in-the-program) |

In the healthy state the three `failed…` fields are empty. `service.changecount` on the service increases with every change. For clients there is the same as `JakartarsClientRuntime`, see [Clients](./osgi-client#finding-errors).

**4. If the service is missing,** `scr:info org.gecko.sjrws.whiteboard.Whiteboard` in the Gogo shell shows whether the configuration or a transport is missing.

## Messages in the log

Every error of a service is in the log once when it occurs, and once more when it is fixed (`The … is available now`). The levels are explained in [Finding errors](./troubleshooting).

### Startup and configuration

| Message | Level | Meaning | What to do |
|---|---|---|---|
| `The whiteboard is available at …` | `INFO` | The server runs at these addresses | |
| `It can only be reached from this computer or container. …` | `INFO` | The server listens only on loopback | for access from the network and in every container, set `sjrws.host=0.0.0.0` |
| `The server cannot be started at http://…, so no application can be reached and there is no JakartarsServiceRuntime. It is tried again until it works, at least every 30 seconds. …` | `ERROR` | The port is in use, or the address does not exist on this computer. SJRWS retries on its own, first after one second, then at growing intervals | stop the other program or change `sjrws.port` or `sjrws.host`. Often it is just the previous process still holding the port for a moment. The further attempts are logged only under `DEBUG` |
| `The new configuration of org.gecko.sjrws.whiteboard is not valid, the previous one is kept: …` | `ERROR` | A changed configuration contains an invalid value. The server keeps running with the old one | correct the named value |
| `The HTTP server of the JDK has one set of limits for the whole Java virtual machine, … This server therefore runs with other limits than configured: …` | `WARNING` | only `server.jdk`: limits apply per process and are already fixed | set the named system properties when the JVM starts, or use Jetty or Netty, see [Settings of the JDK server](./configuration#settings-of-the-jdk-server) |
| `The limits of the HTTP server of the JDK have no effect, because something else in this Java virtual machine has used that server before, …` | `WARNING` | only `server.jdk`: for example a Java agent for metrics was faster. Slow headers and the number of connections have no limit | set the named system properties when the JVM starts, or use Jetty or Netty |
| `The whiteboard of the configuration org.gecko.sjrws.whiteboard is not started: …` | `WARNING` | only `server.servlet`: the filter in `osgi.http.whiteboard.target` matches no `HttpServiceRuntime` with an address or is invalid, or the configuration contains `sjrws.tls.*`. There is no `JakartarsServiceRuntime`. The message appears once per cause | compare the filter with the service properties of the `HttpServiceRuntime`, for example `id`. Remove `sjrws.tls.*` and configure TLS in the container. The whiteboard starts on its own as soon as a matching `HttpServiceRuntime` appears or the configuration is right |
| `The selected HTTP runtimes have different context paths. …` | `WARNING` | only `server.servlet`: the selected containers have different context paths, only the addresses with the path of the first one are published | select one container with `osgi.http.whiteboard.target` or give all of them the same path |
| `All applications share their sessions, because sjrws.session.shared is set` and `All applications share the sessions of the context which is selected by osgi.http.whiteboard.context.select` | `INFO` | only `server.servlet`: shared sessions are switched on | check whether that is intended, see [Sessions](./osgi#sessions) |
| `sjrws-whiteboard: the update after a change of services was not complete after … seconds, the caller does not wait any longer. …` (also `sjrws-client-whiteboard`) | `WARNING` | A bundle registered or unregistered a service and waited for the whiteboard to take the change over. That took longer than the time named in the message. The update goes on, nothing is lost | nothing, if it only appears during the start or on a slow or busy machine, for example a small device or an emulated processor. If it appears in normal operation: a request uses the service for that long, or a service listener waits for a lock which the registering thread holds |
| `sjrws-whiteboard: the update after a change of services or of the configuration was aborted, …` (also `sjrws-client-whiteboard`) | `ERROR` | An error in SJRWS. Changes may be missing until the next one. A service or a configuration which does not work is reported on its own and does not lead to this | please report it with the stack trace |

### Applications, resources and extensions

The messages have the form `The <kind> "<name>" (service <ID>, bundle <bundle>) is not available: <reason>`. The same reason is in the DTO.

| Reason | Level | Meaning | What to do |
|---|---|---|---|
| `it is locked, because it would run without the extension …, which cannot be used: … Repair or remove this extension.` | `ERROR` | An application is locked because a filter or feature cannot be used for it. It answers with 404 | repair or remove the named extension, see [Locked applications](./troubleshooting#locked-applications) |
| `it cannot be set up: …` | `WARNING` | The service throws an exception during setup, it is attached | fix the cause in the bundle of the service |
| `the service cannot be obtained` | `WARNING` | The framework does not deliver the service, for example because its component does not become active | check the component with `scr:info` |
| `the filter … is not valid: …` | `WARNING` | A filter in `osgi.jakartars.application.select`, `osgi.jakartars.extension.select` or `osgi.jakartars.whiteboard.target` is not a valid LDAP filter | correct the filter |
| `its name is already used by …` | `WARNING` | Two services have the same `osgi.jakartars.name`. The one with the higher ranking wins | change one name |
| `it is not registered under a type of an extension, for example ContainerRequestFilter` | `WARNING` | The service has `osgi.jakartars.extension=true`, but is not registered under any type of an extension | name the type in `service = …` of the component |
| `the name … is not allowed, only generated names start with a dot` | `WARNING` | A name of your own in `osgi.jakartars.name` starts with a dot | change the name. Only `.default` for an application is allowed |
| `the path … is already used by …` | `INFO` | Two applications have the same path, the other one wins | change `osgi.jakartars.application.base` |
| `there is no application for …` | `INFO` | The filter in `osgi.jakartars.application.select` matches no application | at startup often only temporary. Otherwise check the filter or the name of the application |
| `the … has no extension for …` | `INFO` | An extension required with `osgi.jakartars.extension.select` is missing. The service does not run without it | install the bundle of the extension or check the filter |
| `the application for … is not available itself` | `INFO` | The selected application is faulty itself | fix its message |

For clients the messages read `The … is not available: …` and `The problem with the … is solved`, see [Clients](./osgi-client#finding-errors).

### Individual requests

| Message | Level | Meaning | What to do |
|---|---|---|---|
| `Unexpected error <ID> in <method>` | `ERROR` | A resource or a provider has thrown an exception that nobody maps. The client gets 500 with the same ID in the header `X-Error-Id` | search for the place in the log with the ID from the response, the stack trace is there |
| `Unexpected error <ID>: the exception mapper … failed` | `ERROR` | An `ExceptionMapper` has failed itself | correct the mapper |
| `A request failed with status <status>` | `WARNING` | An exception with a cause was mapped to a status of 500 or above | check the attached cause |
| `The application at "<path>" processes <N> requests at the same time, which is its limit sjrws.application.max.requests. …` | `WARNING`, only once | The [limit of the application](./configuration#limit-per-application) is reached, further requests to it get 503 |
| `There are <N> suspended requests and event streams, which is the limit sjrws.max.suspended. …` | `WARNING`, only once | The limit for suspended requests and event streams is reached, further ones get 503 | see [503](#_503-where-it-comes-from) |
| `A request to <method> got no response within <N> seconds and is answered with the status 503. …` | `WARNING` | An `AsyncResponse` was not resumed or a `CompletionStage` was not completed | correct the method, set your own timeout with `AsyncResponse.setTimeout` or change `sjrws.suspend.timeout` |
| `The method … failed after its response was sent. The client does not learn about it. …` | `WARNING` | Error after the response was sent | fix the cause in the method |
| `The event stream of … was aborted because an event or the response headers could not be written. …` | `WARNING` | An event could not be written, for example because a `MessageBodyWriter` is missing | fix the attached cause. A client that ends the connection is logged only under `DEBUG` |
| `A completion callback failed. …` and `A connection callback failed. …` | `WARNING` | A callback of the application has thrown an exception. The request is completed anyway | correct the callback |
| `A request failed outside of the application and its connection is terminated. …` | `ERROR` | an error in SJRWS or in a transport | report it with the attached cause |

Query, headers, bodies and client addresses are never in the log, see [Security](./security).

## 503: where it comes from {#_503-where-it-comes-from}

| Cause | Recognizable by | What to do |
|---|---|---|
| `sjrws.max.requests` concurrent requests are in progress, and after one second of waiting none was finished | `Retry-After: 1`, no line in the log | check why requests take long. If processor and memory are free, increase `sjrws.max.requests` |
| An application processes `sjrws.application.max.requests` requests at the same time | `Retry-After: 1` immediately, `WARNING` once in the log with the path of the application. Other applications answer | check why the requests of this application take long, or increase its [limit](./configuration#limit-per-application) |
| `sjrws.max.suspended` suspended requests and event streams are open | `Retry-After: 1`, `WARNING` once in the log | clients do not close their event streams, or there really are that many. Then increase `sjrws.max.suspended` and `sjrws.max.connections` |
| A suspended request got no response for `sjrws.suspend.timeout` seconds | no `Retry-After`, `WARNING` with the method | correct the method or change the timeout |
| The server stops or restarts after a changed configuration | `Retry-After: 1` and `Connection: close` for new requests. Suspended requests get 503 immediately | nothing, the client tries again. Running requests get `sjrws.shutdown.timeout` seconds |
| The service of a suspended resource was unregistered | 503 without `Retry-After` | nothing, see [Dynamics](./dynamics) |
| The application calls `AsyncResponse.cancel()` or returns 503 itself | depends on the application | search in the application |

How the limits relate to each other is explained in [Suspended requests and event streams](./configuration#waiting-requests-and-event-streams).

## Troubleshooting

| Symptom | Cause | Remedy |
|---|---|---|
| No port open, no `JakartarsServiceRuntime` | The configuration `org.gecko.sjrws.whiteboard` is missing, no transport is installed, or the first configuration is invalid | create the configuration, it may be empty. `scr:info org.gecko.sjrws.whiteboard.Whiteboard` shows what is missing. An invalid value is named in the log of Declarative Services |
| No port open, `ERROR` `The server cannot be started at …` | port in use or address unknown | stop the other program, change `sjrws.port` or `sjrws.host` |
| Connection refused from another computer or from outside the container, locally it works | The server listens on `localhost` | `sjrws.host=0.0.0.0`. At startup the log contains `It can only be reached from this computer or container` |
| 404 for every address | The path is wrong: `sjrws.context.path` is empty if not set, with the Jersey whiteboard it was `/rest`. In the Servlet Whiteboard the path of the container comes in front of it | take the address from `osgi.jakartars.endpoint` and append `osgi.jakartars.application.base` and `@Path`. For the [migration](./migration), set `sjrws.context.path=rest` |
| 404 for one application, others run | The application is locked or faulty, or its resource is in `failedResourceDTOs` | read `ERROR` and `WARNING` in the log and the DTO, see [Locked applications](./troubleshooting#locked-applications) |
| 404 right after startup, shortly afterwards it works | The `JakartarsServiceRuntime` is registered before the applications can be reached | wait for `service.changecount` or the DTO, not only for the service |
| 421 | The name in the `Host` header is not allowed. Typical: access through a reverse proxy or a name of your own to a server that listens on loopback | enter the name in `sjrws.allowed.hosts` |
| 400 with `Connection: close` | The request is ambiguous or invalid: no, several or invalid `Host` headers (also with HTTP/1.0), `Content-Length` together with `Transfer-Encoding`, a transfer coding other than `chunked` (501 with the server of the JDK), several `Content-Length`, a path that cannot be normalized unambiguously, more than 32 media types in `Accept` | correct the client or proxy. Differences between the web servers are under [Custom transports](./transport#differences-between-the-supplied-transports) |
| 413 | The body is larger than `sjrws.max.entity.size` | increase the limit and consider the consequences for the memory, or send smaller requests. The server of the JDK answers only when the client has finished sending, see [Configuration](./configuration) |
| 431 or closed connection without a response | The headers are larger than `sjrws.max.header.size`. The server of the JDK closes the connection, Jetty and Netty answer with 431 | increase the limit or make cookies and tokens smaller |
| 500 with header `X-Error-Id` | unexpected exception in the application | search for the ID in the log |
| 500 for a parameter | There is no conversion from a string for the type of a parameter. During setup there was a `WARNING` in the log | register a `ParamConverterProvider` or change the type, see [Finding errors](./troubleshooting) |
| 503 | see [above](#_503-where-it-comes-from) | |
| Connection ends after 30 seconds in the middle of an upload or download | `sjrws.request.timeout` | increase it |
| Changed limits have no effect with `server.jdk` | The server of the JDK reads them once per process | set system properties at startup, see [Settings of the JDK server](./configuration#settings-of-the-jdk-server) |
| TLS: server does not start | store, password or `client.auth` without `truststore` | The message names the property, see [TLS](./configuration#tls) |
| Servlet filter for the login has no effect | It applies only in the default context, every application has its own | see [Sessions](./osgi#sessions) |
| Bundles cannot be resolved | `org.osgi.service.jakartars` 2.0.0 is installed, or a bundle imports `jakarta.ws.rs` only up to below 4 | remove the API bundle, rebuild your own bundles, see [Migration](./migration) |
| `@Reference Client` is not satisfied | no client transport installed, the configured one is missing, or an extension from `extension.filters` is missing | read `failedClientDTOs` of the `JakartarsClientRuntime` and the log |

### Messages of the client {#messages-of-the-client}

If a call fails, the client throws a `ProcessingException`. Its message is the same with every transport, the exception of the HTTP client is the cause (`getCause()`).

| Message starts with | Did the request reach the server? | What to do |
|---|---|---|
| `The host name of … cannot be resolved, so nothing was sent.` | no | check the name and the name resolution of the computer |
| `Cannot connect to …, so nothing was sent: nobody listens there or the host is not reachable.` | no | check address, server and network. Does the server listen only on `localhost`? |
| `No connection to … within … ms, so nothing was sent.` | no | check address and network or increase `sjrws.client.connect.timeout` |
| `No secure connection to …, so nothing was sent: the certificate is not trusted or not for this host name, or client and server have no TLS version or cipher in common.` | no | check `sjrws.client.tls.truststore`. The name in the address must be in the certificate. If the server requires a client certificate, set `sjrws.client.tls.keystore` |
| `No response from … within … ms. The server may still process the request.` | possibly | check the server or increase `sjrws.client.read.timeout`. Do not repeat blindly if the request changes something |
| `The connection to … was closed before the response was complete. The server may have processed the request.` | possibly | check server and proxies, for example their timeouts |
| `The server sent nothing for … ms while the response was read, so the response is incomplete.` | yes | check the server or increase `sjrws.client.read.timeout` |
| `The server delivered less than … bytes per second while the response was read, so the response is incomplete.` | yes | The body arrives too slowly. Check server and line. If the stream is slow on purpose, lower `sjrws.client.min.data.rate` or set it to `0` |
| `The response was not complete … ms after the request was sent, the rest is not read.` | yes | increase `sjrws.client.total.timeout` or do not set it |
| `The entity of the response is larger than … bytes, the most that is collected in memory.` | yes | read the response as an `InputStream` or increase `sjrws.client.max.entity.size` |
| `The response has several Content-Length headers which differ, …` | yes | check server and proxies |
| `The client was closed while the request to … was running, so there is no response.` | possibly | close the client only when all calls are finished |
| `The request to … failed without a response (…).` | possibly | read the cause of the exception |

An `IllegalStateException` does not come from the network, but from the state of the client:

| Message starts with | Meaning | What to do |
|---|---|---|
| `The client cannot be used: the client transport "…" is not available.` | The transport from `sjrws.client.transport` is missing. The message names the available ones | install the transport or change the setting |
| `The client cannot be used: there is no client transport.` | no transport installed | install `org.gecko.sjrws.client.jdk`, for example |
| `The client transport "…" cannot be started, a library is missing: …` | The transport lacks a library | provide the named class, see [Transports](./configuration#transports) |
| `The client was replaced, because its configuration changed or it was removed. Nothing was sent.` | In OSGi the client was reconfigured or removed | obtain the service again, most easily with a dynamic or newly activated reference |
| `The client is not available, it was removed or a required extension is missing` | An extension from `extension.filters` is missing | see [What happens on changes](./osgi-client#what-happens-on-changes) |
| `The client is closed` | `close()` was already called | build a new client |

## Checklist for production

Every item names the setting. The reason and the consequences are explained in [Configuration](./configuration).

**Reachability**

- [ ] `sjrws.host` is set deliberately: `0.0.0.0` or a fixed address for access from the network, `localhost` behind a reverse proxy on the same computer.
- [ ] `sjrws.port` is chosen as a fixed value, not `0`.
- [ ] `sjrws.allowed.hosts` contains the names under which clients and proxy address the server. No `*` if browsers have access.
- [ ] Behind a reverse proxy: `X-Forwarded-*` is ignored. SJRWS does not evaluate client certificates from headers of the proxy.

**TLS**

- [ ] If the server does not listen only on loopback, `sjrws.tls.keystore` is set or a proxy takes over TLS.
- [ ] Passwords are in `keystore.password.file` and `truststore.password.file`, the files are readable only for the user of the process.
- [ ] With client certificates: `sjrws.tls.client.auth=mandatory`, and `sjrws.tls.truststore` contains only your own certificate authority or the allowed certificates.
- [ ] Clients with their own certificate authority have `sjrws.client.tls.truststore`.

**Limits**

- [ ] `sjrws.max.entity.size`, `sjrws.max.requests` and the heap fit together: in the worst case their product is in memory.
- [ ] `sjrws.max.connections` is at least `sjrws.max.requests` + `sjrws.max.suspended`.
- [ ] With event streams or long polling: `sjrws.max.suspended` covers the expected clients.
- [ ] With `server.jdk`: only one server per process, or the system properties are set at startup.
- [ ] On small devices: settings of the JVM and smaller limits from [Resource usage](./resources#settings-for-small-devices), above all `-XX:+ExitOnOutOfMemoryError`.
- [ ] Clients: `sjrws.client.read.timeout` and `sjrws.client.max.entity.size` fit the responses, every `Response` is in a `try`-with-resources.

**Headers and application**

- [ ] `sjrws.security.headers` is `true`, or a proxy sets all headers.
- [ ] Every application requires its filter for the login with `osgi.jakartars.extension.select`. If it is missing, the application cannot be reached instead of being open.
- [ ] What a client needs for security is in `extension.filters`.
- [ ] What the application must do itself is under [Security](./security#what-the-application-has-to-do-itself).

**Monitoring**

- [ ] `ERROR` and `WARNING` of the loggers `org.gecko.sjrws` are collected.
- [ ] The `failed…` fields in the DTO of the `JakartarsServiceRuntime` and of the `JakartarsClientRuntime` are checked, for example on every change of `service.changecount`.
- [ ] Only one `ServerTransport` is installed, and `org.osgi.service.jakartars` is not installed.
