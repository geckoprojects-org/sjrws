# JSON

The core contains no JSON. There are two modules, which can also be combined.

| Module | For | Additionally needs |
|---|---|---|
| `json.nano` | `Map`, `List`, `JsonObject`, `JsonArray` | nanojson (33 KB) |
| `json.b` | arbitrary classes and records, JSON-P | an implementation of JSON-B and JSON-P, for example Yasson and Parsson |

Without OSGi the module on the classpath is enough, server and client find it themselves. This can be switched off with the property `jakarta.ws.rs.loadServices=false`. In OSGi each module is an extension for all applications and clients.

```java
@GET
@Produces(MediaType.APPLICATION_JSON)
public Map<String, Object> status() {
	return Map.of("ok", true, "temperature", 21.5);
}
```

- The providers of the application always take precedence, even over the mandatory standard providers.
- The server answers invalid JSON with 400. On the client there is a `ProcessingException`.
- `json.nano` allows at most 100 levels, so that deeply nested data does not fill the stack.
- `json.nano` allows at most 1000 characters per number, because longer numbers cost a lot of computing time when converted. The response is 400.
- `json.nano` delivers the elements in the declared class: `List<Long>` contains `Long`, even for small numbers. Possible are `Object`, `String`, `Boolean`, `Number`, `Integer`, `Long`, `Short`, `Byte`, `Double`, `Float`, `BigInteger`, `BigDecimal` as well as `Map`, `List` and `Collection` of these. If an element does not fit, for example a text or `1.5` in `List<Long>`, the response is 400. Other element classes are left to other providers.
- A `ContextResolver<Jsonb>` supplies a `Jsonb` instance of your own.
- `json.b` looks for the implementation with the first JSON entity. If it is missing, the response is 500 with a message in the log, and the next entity looks again. In OSGi the module releases `Jsonb` and the factories of JSON-P as soon as a bundle stops, is updated or is removed. A replaced implementation therefore applies without a restart.
- Without OSGi every client and every server has its own `Jsonb` instance. Clients should therefore be reused.

## Bundles for your own classes

`json.nano` only knows maps and lists. Your own classes and records work with `json.b`, which consists of exactly these JARs, about 610 KB together:

| Maven | Content |
|---|---|
| `org.geckoprojects.sjrws:org.gecko.sjrws.json.b` | the module of SJRWS |
| `jakarta.json.bind:jakarta.json.bind-api:3.0.1` | API of JSON-B |
| `jakarta.json:jakarta.json-api:2.1.3` | API of JSON-P |
| `org.eclipse.yasson:yasson:3.0.5` | implements JSON-B |
| `org.eclipse.parsson:parsson:1.1.9` | implements JSON-P |

Parsson alone is not enough, it only knows JSON-P. In OSGi the two APIs find their implementation via the Service Loader. For that a Service Loader Mediator is needed in addition, for example `org.apache.aries.spifly.dynamic.bundle`.

## EMF

The module `codec` connects Eclipse Fennec Codec with SJRWS, to read and write EMF objects without Jersey and HK2. The readers, the writers and annotations such as `@CodecConfig` come from the bundle `org.eclipse.fennec.codec.rest.base`, existing applications therefore run unchanged.

- Install `codec` and `org.eclipse.fennec.codec.rest.base`, but **not** `org.eclipse.fennec.codec.rest`. That is the variant for Jersey and contains the base as well, so all readers and writers would exist twice. If a resolver chooses the bundles, exclude it there, in a bndrun with `-runblacklist`.
- It applies to the default application and to applications with the property `emf=true`.
- `@Context ResourceSet` supplies one `ResourceSet` per request. It is released as soon as the response is complete.
- The body of a request is data: no address which it names is opened, neither a namespace nor a schema location nor a reference to another document, and no class is loaded. Models have to be registered in the server. A reference to a document which is not loaded stays an unresolved proxy, and `@ValidateContent` then answers with 400. If an application trusts its clients, `@ResourceOption(key = "codec.loadReferencedResources", value = "true")` allows to load referenced documents.
- A method that returns an `EObject` sends this object with its contents, not its container and not other roots of its resource.
- Also needed are EMF, `org.eclipse.fennec.codec`, `.codec.api`, `.codec.metadata`, `org.eclipse.fennec.emf.osgi.metadata` and `.emf.osgi.component.minimal`.

So far Fennec Codec exists only as a snapshot. Therefore the module is not part of releases of SJRWS and is built separately, see [Tests and conformance](./tests).

## Custom types for `@Context`

A `ContextValueProvider` supplies a value for every request that can be injected with `@Context`. It replaces the binders of HK2:

```java
@Component(service = Feature.class)
@JakartarsExtension
@JakartarsName("CodecResourceSetFeature")
public class ResourceSetFeature implements Feature {

	@Reference(policy = ReferencePolicy.DYNAMIC, policyOption = ReferencePolicyOption.GREEDY)
	private volatile ResourceSetProvider provider;

	@Override
	public boolean configure(FeatureContext context) {
		context.register(new ContextValueProvider<ResourceSet>() {
			@Override
			public Class<ResourceSet> type() {
				return ResourceSet.class;
			}

			@Override
			public ResourceSet create(ContainerRequestContext request) {
				return provider.getResourceSet(request);
			}

			@Override
			public void release(ResourceSet value, ContainerRequestContext request) {
				provider.releaseResourceSet(value, request);
			}
		});
		return true;
	}
}
```

The value is only created on first use and is released with `release` after the request.
