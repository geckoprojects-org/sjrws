# Proposal: Bind whiteboard extensions to Jakarta REST clients

| | |
|---|---|
| Target | OSGi Compendium, Whiteboard Specification for Jakarta RESTful Web Services (chapter 151), version 2.0 or later |
| Status | Draft, not submitted |
| Prototype | [SJRWS](https://github.com/geckoprojects-org/sjrws), bundle `org.eclipse.osgitech.sjrws.client` |

## Summary

A new service property, `osgi.jakartars.client.select`, lets a whiteboard extension select the clients it is added to. It does for clients what `osgi.jakartars.application.select` does for applications.

## Problem

The whiteboard binds extensions such as `MessageBodyReader`, `MessageBodyWriter`, `ContextResolver` and `Feature` to applications, which are always on the server side. The specification also provides a `ClientBuilder` service, but no way to bind extensions to it.

An extension that both sides need is therefore registered twice: once as a whiteboard service, and once in the code of every bundle that builds a client. That code has to track the extension and rebuild the client whenever the extension comes or goes.

## Proposed service properties

### On an extension: `osgi.jakartars.client.select`

- **Type:** `String+`. Each entry must be a valid OSGi filter.
- **Meaning:** the extension is added to every client whose service properties match at least one of the filters.
- **Default:** without this property, the extension is not added to any client unless a client requires it (see below).
- **Independent of `osgi.jakartars.extension`:** with both properties, an extension is used by applications and clients. With only `client.select`, it is used by clients alone.

```java
@Component
@JakartarsExtension
@JakartarsName("codec")
@JakartarsClientSelect("(osgi.jakartars.name=broker)")
@Consumes("application/json")
public class Codec implements MessageBodyReader<Model> { ... }
```

### On a client: `osgi.jakartars.name`

A client has a name, so that extensions can select it and components can reference it. The name `.default` belongs to the client that always exists.

```java
@Reference(target = "(osgi.jakartars.name=broker)")
private ClientBuilder builder;
```

How named clients are created and configured is left to the implementation.

### On a client: `osgi.jakartars.extension.select`

The existing property gets a meaning for clients: the client requires a matching extension for each filter. A matching extension is added even if it does not select the client. While a required extension is missing, the services of the client are not registered.

## Proposed behavior

1. **Eligible extensions.** An extension must be registered under at least one type a client supports: `ClientRequestFilter`, `ClientResponseFilter`, `MessageBodyReader`, `MessageBodyWriter`, `ReaderInterceptor`, `WriterInterceptor`, `ContextResolver`, `Feature` or `RxInvokerProvider`.
2. **Order and duplicates.** Extensions are ordered by service ranking, then by service id. If several have the same name, only the best one is used.
3. **Dependencies between extensions.** `osgi.jakartars.extension.select` on an extension is evaluated for each client, against the client's properties and the other extensions selected for it.
4. **Changes.** Clients that are already built use the new set of extensions for new requests. Requests in progress finish with the set they started with.
5. **Missing requirements.** If a required extension goes away, clients that are already built fail with an `IllegalStateException` instead of continuing without it. This matters for extensions that add credentials or check responses.

## Compatibility

The change is additive. Existing extensions do not have the new property, so they do not start to affect outgoing requests. This is deliberate: a filter that adds credentials or logs content must not be applied to clients unasked.

## Alternatives considered

| Alternative | Why not |
|---|---|
| Add every extension to every client | Existing extensions would change outgoing requests without being asked to |
| Reuse `osgi.jakartars.application.select` | Clients and applications share the property `osgi.jakartars.name`, so existing filters such as `(osgi.jakartars.name=*)` would suddenly match clients |
| An implementation-specific property | Extensions would no longer be portable between implementations |

## Open questions

1. Should the specification define how named clients are configured, or only how extensions are bound to them?
2. Should `JakartarsServiceRuntime` report clients and failed client extensions in its DTOs, or should this be a separate service?
3. Should a ready-to-use `Client` be registered as a service next to `ClientBuilder`?
4. Is applying changes to clients that are already built mandatory, or optional for implementations?

## Differences in the prototype

- The prototype currently accepts a single filter in `osgi.jakartars.client.select`, not `String+`.
- It additionally registers a ready-to-use `Client` service.
- Named clients are created by the factory PID `org.eclipse.osgitech.sjrws.client`.
- Clients and failed client extensions are not reported in DTOs.
