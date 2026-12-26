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

## Bundles für eigene Klassen

`json.nano` kennt nur Maps und Listen. Eigene Klassen und Records gehen mit `json.b`, dazu gehören genau diese JARs, zusammen etwa 610 KB:

| Maven | Inhalt |
|---|---|
| `org.geckoprojects.sjrws:org.eclipse.osgitech.sjrws.json.b` | das Modul von SJRWS |
| `jakarta.json.bind:jakarta.json.bind-api:3.0.1` | API von JSON-B |
| `jakarta.json:jakarta.json-api:2.1.3` | API von JSON-P |
| `org.eclipse:yasson:3.0.5` | setzt JSON-B um |
| `org.eclipse.parsson:parsson:1.1.9` | setzt JSON-P um |

Parsson allein genügt nicht, es kennt nur JSON-P. In OSGi finden die beiden APIs ihre Umsetzung über den Service Loader. Dafür ist zusätzlich ein Service Loader Mediator nötig, zum Beispiel `org.apache.aries.spifly.dynamic.bundle`.

## EMF

Das Modul `codec` liest und schreibt EMF-Objekte mit Eclipse Fennec Codec. Es ist eine Kopie von `org.eclipse.fennec.codec.rest` ohne Jersey und HK2. Paketnamen, Annotationen wie `@CodecConfig` und Fehlermeldungen sind dieselben, vorhandene Anwendungen laufen deshalb unverändert.

- Es ersetzt das Original, installiert wird nur eines von beiden.
- Es gilt wie das Original für die Standardanwendung und für Anwendungen mit der Eigenschaft `emf=true`.
- `@Context ResourceSet` liefert ein `ResourceSet` je Request. Es wird freigegeben, sobald die Antwort vollständig ist.
- Nötig sind EMF, `org.eclipse.fennec.codec`, `.codec.api`, `.codec.metadata`, `org.eclipse.fennec.emf.osgi.metadata` und `.emf.osgi.component.minimal`.

Fennec Codec gibt es bisher nur als Snapshot. Deshalb gehört das Modul nicht zu Releases von SJRWS und wird mit `mvn verify -Pcodec` gebaut.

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
