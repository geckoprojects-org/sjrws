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
- `json.nano` erlaubt höchstens 1000 Zeichen je Zahl, denn längere Zahlen kosten beim Umwandeln viel Rechenzeit. Die Antwort ist 400.
- `json.nano` liefert die Elemente in der deklarierten Klasse: `List<Long>` enthält `Long`, auch bei kleinen Zahlen. Möglich sind `Object`, `String`, `Boolean`, `Number`, `Integer`, `Long`, `Short`, `Byte`, `Double`, `Float`, `BigInteger`, `BigDecimal` sowie `Map`, `List` und `Collection` davon. Passt ein Element nicht, zum Beispiel ein Text oder `1.5` in `List<Long>`, ist die Antwort 400. Andere Elementklassen bleiben anderen Providern überlassen.
- Eine eigene `Jsonb`-Instanz liefert ein `ContextResolver<Jsonb>`.
- `json.b` sucht die Implementierung beim ersten JSON-Entity. Fehlt sie, ist die Antwort 500 mit einer Meldung im Log, und das nächste Entity sucht erneut. In OSGi gibt das Modul `Jsonb` und die Fabriken von JSON-P frei, sobald ein Bundle stoppt, aktualisiert oder entfernt wird. Eine ausgetauschte Implementierung gilt deshalb ohne Neustart.
- Ohne OSGi hat jeder Client und jeder Server seine eigene `Jsonb`-Instanz. Clients sollten deshalb wiederverwendet werden.

## Bundles für eigene Klassen

`json.nano` kennt nur Maps und Listen. Eigene Klassen und Records gehen mit `json.b`, dazu gehören genau diese JARs, zusammen etwa 610 KB:

| Maven | Inhalt |
|---|---|
| `org.geckoprojects.sjrws:org.gecko.sjrws.json.b` | das Modul von SJRWS |
| `jakarta.json.bind:jakarta.json.bind-api:3.0.1` | API von JSON-B |
| `jakarta.json:jakarta.json-api:2.1.3` | API von JSON-P |
| `org.eclipse.yasson:yasson:3.0.5` | setzt JSON-B um |
| `org.eclipse.parsson:parsson:1.1.9` | setzt JSON-P um |

Parsson allein genügt nicht, es kennt nur JSON-P. In OSGi finden die beiden APIs ihre Umsetzung über den Service Loader. Dafür ist zusätzlich ein Service Loader Mediator nötig, zum Beispiel `org.apache.aries.spifly.dynamic.bundle`.

## EMF

Das Modul `codec` verbindet Eclipse Fennec Codec mit SJRWS und liest und schreibt so EMF-Objekte ohne Jersey und HK2. Reader, Writer und Annotationen wie `@CodecConfig` kommen aus dem Bundle `org.eclipse.fennec.codec.rest.base`, vorhandene Anwendungen laufen deshalb unverändert.

- Installiert werden `codec` und `org.eclipse.fennec.codec.rest.base`, aber **nicht** `org.eclipse.fennec.codec.rest`. Das ist die Variante für Jersey und enthält die Basis ebenfalls, alle Reader und Writer wären doppelt vorhanden. Wählt ein Resolver die Bundles aus, gehört sie dort ausgeschlossen, in einem bndrun mit `-runblacklist`.
- Es gilt für die Standardanwendung und für Anwendungen mit der Eigenschaft `emf=true`.
- `@Context ResourceSet` liefert ein `ResourceSet` je Request. Es wird freigegeben, sobald die Antwort vollständig ist.
- Der Body eines Requests besteht nur aus Daten: Keine Adresse, die er nennt, wird geöffnet, weder ein Namespace noch eine Schema-Adresse noch ein Verweis auf ein anderes Dokument, und keine Klasse wird geladen. Modelle müssen im Server registriert sein. Ein Verweis auf ein Dokument, das nicht geladen ist, bleibt ein unaufgelöster Proxy, und `@ValidateContent` antwortet dann mit 400. Vertraut eine Anwendung ihren Clients, erlaubt `@ResourceOption(key = "codec.loadReferencedResources", value = "true")` das Laden solcher Dokumente.
- Eine Methode, die ein `EObject` zurückgibt, sendet dieses Objekt mit seinem Inhalt, nicht seinen Container und keine anderen Wurzeln seiner Resource.
- Außerdem nötig sind EMF, `org.eclipse.fennec.codec`, `.codec.api`, `.codec.metadata`, `org.eclipse.fennec.emf.osgi.metadata` und `.emf.osgi.component.minimal`.

Fennec Codec gibt es bisher nur als Snapshot. Deshalb gehört das Modul nicht zu Releases von SJRWS und wird getrennt gebaut, siehe [Tests und Konformität](./tests).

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
