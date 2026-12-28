# Clients and client binding

In OSGi, extensions are services. The whiteboard of the specification binds them only to applications on the server. SJRWS extends this to clients: a message body reader is registered once and is available to server and client.

::: info State of the specification
Names and behavior follow the draft for configurable clients in [osgi/osgi#607](https://github.com/osgi/osgi/issues/607). It is not published yet and can change. `osgi.jakartars.client.select` is our addition.
:::

## Getting a client

The default client `.default` is there as soon as a [transport](./configuration#transports) is installed:

```java
@Reference
private ClientBuilder builder;   // prototype, everyone gets their own

@Reference
private Client client;           // fully built, shares the connections
```

Further clients are created by configuration. Every configuration of the factory PID `org.gecko.sjrws.client` is a client, its name is in `name`. Without `name`, the part after `~` applies:

```json
{
  "org.gecko.sjrws.client~broker": {
    "sjrws.client.read.timeout:Integer": 5000,
    "sjrws.client.tls.truststore": "/etc/sjrws/broker.p12",
    "extension.filters": ["(osgi.jakartars.name=codec)"]
  }
}
```

```java
@Reference(target = "(osgi.jakartars.client.name=broker)")
private Client client;
```

The factory PID is also on the `ClientBuilder` service of the default client, in `osgi.jakartars.client.factorypid`.

All [settings of the client](./configuration#client) apply. The default client is not configurable on purpose. Otherwise it would have to be registered at startup first without and then with a configuration, and all components that use it would be activated twice.

## Binding extensions

There are two ways, and they can be combined.

**The extension selects its clients** with `osgi.jakartars.client.select`, one or more filters on the properties of the clients. One of them must match:

```java
@Component
@JakartarsExtension
@JakartarsName("codec")
@JakartarsClientSelect("(osgi.jakartars.client.name=broker)")
@Consumes("application/json")
public class Codec implements MessageBodyReader<Model> { … }
```

| Properties of the extension | Applies to |
|---|---|
| only `osgi.jakartars.extension=true` | applications |
| only `osgi.jakartars.client.select` | clients |
| both | applications and clients |

**The client requires extensions** with `extension.filters`. This also works with existing extensions that know nothing about client binding. As long as a required extension is missing, the service does not exist. So a component with a reference to it starts only when the client is complete.

## What happens on changes

- When an extension comes or goes, clients that are already built also get the new set, all at once.
- If a required extension is missing, clients that are already built throw an `IllegalStateException`. They never continue to work without it.
- Running calls are completed with the extensions they started with. A call runs until the body of the response is read or the `Response` is closed. So `readEntity` after `get()` also still uses the reader that existed when the request was sent. The exceptions are event streams and responses that were buffered with `bufferEntity()`: they are read with the extensions that exist at the time of reading.
- Unregistering an extension waits for running calls, at most `sjrws.client.shutdown.timeout` seconds per client.
- If the configuration of a client changes or the client is removed, running calls are still completed. Its connections are closed afterwards, after `sjrws.client.shutdown.timeout` seconds at the latest. New calls through the old service throw an `IllegalStateException`.

## Finding errors

The service `JakartarsClientRuntime` provides the state of all clients as a DTO, `service.changecount` changes with it:

```java
for (FailedClientDTO failed : runtime.getRuntimeDTO().failedClientDTOs) {
	System.out.println(failed.name + ": " + failed.message);
}
```

`unsatisfiedFilters` names the filters for which an extension is missing. `failedExtensionDTOs` contains extensions that select a client and are not used. Everything is also in the log, see [Finding errors](./troubleshooting).

A defective extension that selects the client only with `osgi.jakartars.client.select` is reported, and the client works without it. **Whatever is needed for security, for example authentication, therefore belongs in `extension.filters`.**
