<!-- Draft of a comment for osgi/osgi#607. Not posted yet. The branch with the adapted prototype has to be pushed before. -->

This is still valid. I have a prototype of configurable clients in [SJRWS](https://github.com/geckoprojects-org/sjrws), a small Jakarta REST implementation. It follows the design discussed here, including `JakartarsClientRuntime`. Based on that experience, I would like to propose one addition and answer the open questions.

### Addition: an extension can select clients

So far, only the configuration of a client selects extensions, with `extension.filters`. I propose the opposite direction as well, a service property for extensions:

**`osgi.jakartars.client.select`** (`String+`, each entry an OSGi filter): the extension is added to every client whose service properties match at least one of the filters.

```java
@Component
@JakartarsExtension
@JakartarsName("codec")
@JakartarsClientSelect("(osgi.jakartars.client.name=broker)")
@Consumes("application/json")
public class Codec implements MessageBodyReader<Model> { ... }
```

This is the same pattern as `osgi.jakartars.application.select`. The two directions serve different needs:

| | `extension.filters` on the client | `osgi.jakartars.client.select` on the extension |
|---|---|---|
| Decided by | whoever configures the client | whoever provides the extension |
| Extension is missing | the client is not registered | the client works without it |
| Typical use | authentication, a required codec | logging, tracing, an additional format |

- Without the property, an extension is only added to clients that ask for it with `extension.filters`. Existing extensions therefore never affect outgoing requests unasked.
- The property is independent of `osgi.jakartars.extension`. With both, an extension is used by applications and clients. With only `client.select`, it is used by clients alone.

### Answers to the open questions

**What if more than one extension matches a filter?** All of them are added, in the order the specification already defines for extensions. This is consistent with applications. If only one is wanted, the filter can be more specific.

**What if one extension matches more than one filter?** All these filters are satisfied, and the extension is added once.

### Changes at runtime

I suggest specifying what happens to a `Client` that a bundle already uses:

1. If an extension comes or goes, new requests use the new set of extensions. Requests in progress finish with the set they started with.
2. If a required extension goes away, the client service is unregistered. A client that is still held fails with an `IllegalStateException` and does not continue without the extension. This matters for extensions that add credentials or verify responses.

### Reporting problems

I agree with a separate `JakartarsClientRuntime`, so that a client can be used without the server part. A client that waits for an extension is hard to diagnose otherwise. `FailedClientDTO` should therefore name the filters that are not satisfied, not only a failure reason.

A text message in all failed DTOs, including the existing ones on the server side, would help as well. A number alone does not tell which filter is invalid or which class is missing.

### Open points

1. Is applying changes to clients that are already in use mandatory, or optional for implementations?
2. Should the default client be configurable? In the prototype it is not, because it would have to be registered twice at startup.
3. Should the configuration use the plain names `name` and `extension.filters`, or the full service property names?
