# Fehler finden

SJRWS sagt, was nicht funktioniert und warum. Jeder Fehler steht einmal im Log, wenn er auftritt, und noch einmal, wenn er behoben ist.

```
The extension "auth" (service 87, bundle com.example.auth) is not available:
it cannot be set up: java.lang.NoClassDefFoundError: com/example/Token
The application "portal" (service 60, bundle com.example.portal) is not available:
it is locked, because it would run without the extension "auth" ...
```

| Level | Bedeutung |
|---|---|
| `ERROR` | Eine Anwendung ist gesperrt, oder der Server kann nicht starten |
| `WARNING` | Ein Service ist fehlerhaft, zum Beispiel ein ungültiger Filter oder ein doppelter Name |
| `INFO` | Etwas fehlt noch, zum Beispiel eine verlangte Extension. Beim Start ist das oft nur vorübergehend |

Auch Fehler in einzelnen Requests bleiben nicht unsichtbar:

| Lage | Im Log |
|---|---|
| Unerwarteter Fehler, Antwort 500 | `ERROR` mit der ID, die auch im Header `X-Error-Id` der Antwort steht. Das gilt auch, wenn ein `ExceptionMapper` selbst scheitert |
| Eine Methode scheitert, nachdem ihre Antwort schon gesendet ist, etwa nach `AsyncResponse.resume` | `WARNING` mit der Methode. Der Client erfährt davon nichts |
| Ein Event-Stream bricht ab, weil ein Event oder die Header nicht geschrieben werden können | `WARNING` mit der Methode. Ein Client, der die Verbindung beendet, ist kein Fehler und steht nur unter `DEBUG` |
| Ein `CompletionCallback` oder `ConnectionCallback` scheitert | `WARNING`. Die übrigen Callbacks laufen, und der Request wird trotzdem vollständig beendet |
| `server.netty` schließt Verbindungen, weil der Speicher außerhalb des Heaps verbraucht ist | `WARNING`, höchstens einmal pro Minute. Mit `-XX:MaxDirectMemorySize` mehr erlauben, standardmäßig so viel wie der Heap, oder mit `sjrws.max.connections` weniger Verbindungen zulassen |

Ein Parameter mit `@QueryParam`, `@PathParam`, `@HeaderParam`, `@CookieParam`, `@MatrixParam` oder `@FormParam`, für dessen Typ es keine Umwandlung aus einem String gibt, ist ein Fehler der Anwendung. Er steht als Warnung im Log, sobald die Anwendung eingerichtet wird, mit Typ, Annotation und Methode. Die Anwendung startet trotzdem, weil ein `ParamConverterProvider` noch dazukommen kann, im OSGi Whiteboard verlangt das die Spezifikation. Requests, die den Parameter brauchen, bekommen bis dahin Status 500 mit einer Fehler-ID.

## Gesperrte Anwendungen

Kann ein `ContainerRequestFilter`, `DynamicFeature` oder `Feature` nicht benutzt werden, sperrt SJRWS die Anwendungen, für die es bestimmt ist. Der Grund spielt keine Rolle: Die Extension lässt sich nicht einrichten, ihr Service ist nicht zu bekommen, eine Extension, die sie selbst mit `osgi.jakartars.extension.select` verlangt, fehlt, oder ein anderer Service mit höherem Ranking hat denselben `osgi.jakartars.name`. Sonst wäre eine Anwendung ohne ihre Anmeldung erreichbar. Sie antwortet mit 404, bis die Extension benutzbar oder entfernt ist. Andere Anwendungen laufen weiter.

Andere Extensions, zum Beispiel ein `MessageBodyWriter`, fallen einzeln aus.

Scheitert das Einrichten einer Anwendung, sucht SJRWS den Service, an dem es liegt, und meldet genau diesen. Dazu richtet es die Anwendung probeweise mit immer mehr ihrer Services ein. Extensions und die Anwendung selbst werden dabei mehrfach aufgerufen, aber nur im Fehlerfall. Die anderen Anwendungen und die Standardanwendung laufen ohne den fehlerhaften Service weiter. Er wird erneut versucht, wenn sich eine Extension oder einer der beteiligten Services ändert.

Fehlt ein Filter ganz, weil sein Bundle nicht installiert ist, kann SJRWS das nicht wissen. Deshalb sollte eine Anwendung ihre Filter verlangen:

```java
@JakartarsExtensionSelect("(osgi.jakartars.name=auth)")
```

Ist der Filter in `osgi.jakartars.application.select` selbst ungültig, ist unbekannt, welche Anwendung gemeint war. Dann wird nichts gesperrt, sondern nur gewarnt.

## Fehler im Programm auslesen

Der `JakartarsServiceRuntime` liefert alle Fehler als DTO. Die Spezifikation sieht nur eine Zahl als Grund vor, SJRWS ergänzt einen Text:

```java
for (FailedResourceDTO failed : runtime.getRuntimeDTO().failedResourceDTOs) {
	if (failed instanceof FailedResourceMessageDTO details) {
		System.out.println(details.name + ": " + details.message);
	}
}
```

Die Klassen `FailedApplicationMessageDTO`, `FailedExtensionMessageDTO` und `FailedResourceMessageDTO` liegen im Paket `org.gecko.sjrws.runtime.dto`. Aufrufer von außen sehen diese Texte nicht.
