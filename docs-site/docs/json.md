# JSON

Der Kern enthält kein JSON. Es gibt zwei Module, die sich auch kombinieren lassen.

| Modul | Für | Braucht zusätzlich |
|---|---|---|
| `json.nano` | `Map`, `List`, `JsonObject`, `JsonArray` | nanojson (33 KB) |
| `json.b` | beliebige Klassen und Records, JSON-P | eine Implementierung von JSON-B und JSON-P, zum Beispiel Yasson und Parsson |

Ohne OSGi genügt das Modul im Classpath, Server und Client finden es selbst. Abschalten lässt sich das mit der Eigenschaft `jakarta.ws.rs.loadServices=false`. In OSGi ist jedes Modul eine Extension für alle Anwendungen und Clients.

```java
@GET
@Produces(MediaType.APPLICATION_JSON)
public Map<String, Object> status() {
	return Map.of("ok", true, "temperature", 21.5);
}
```

- Die Provider der Anwendung haben immer Vorrang, auch die vorgeschriebenen Standard-Provider.
- Ungültiges JSON beantwortet der Server mit 400. Beim Client gibt es eine `ProcessingException`.
- `json.nano` erlaubt höchstens 100 Ebenen, damit tief verschachtelte Daten den Stack nicht füllen.
- Eine eigene `Jsonb`-Instanz liefert ein `ContextResolver<Jsonb>`.

## EMF

Die Message Body Reader und Writer von Eclipse Fennec (`org.eclipse.fennec.codec.rest`) sind gewöhnliche Extensions und werden wie jede andere gebunden, siehe [Client-Bindung](./osgi-client). Zwei Dinge fehlen dafür derzeit noch in Fennec:

- Das Bundle importiert `jakarta.ws.rs` nur bis Version 4 (ausschließlich) und Jersey-Pakete als Pflicht.
- `CodecResourceSetFeature` stellt das `ResourceSet` über HK2 bereit.

Mit angepassten Importen laufen die HTTP-Tests von Fennec Codec und die Filter-Tests des Fennec Model Atlas auch mit SJRWS. An die Stelle des Features tritt ein [`ContextValueProvider`](#eigene-typen-fur-context).

## Eigene Typen für `@Context`

Ein `ContextValueProvider` liefert für jeden Request einen Wert, der sich mit `@Context` injizieren lässt. Er ersetzt die Binder von HK2:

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

Der Wert entsteht erst bei der ersten Benutzung und wird nach dem Request mit `release` freigegeben.
