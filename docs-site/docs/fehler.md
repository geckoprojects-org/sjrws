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

Ein Parameter mit `@QueryParam`, `@PathParam`, `@HeaderParam`, `@CookieParam`, `@MatrixParam` oder `@FormParam`, für dessen Typ es keine Umwandlung aus einem String gibt, ist ein Fehler der Anwendung. Sie startet nicht, und die Meldung nennt Typ, Annotation und Methode. Abhilfe schafft ein `ParamConverterProvider` oder ein anderer Typ.

## Gesperrte Anwendungen

Lässt sich ein `ContainerRequestFilter`, `DynamicFeature` oder `Feature` nicht einrichten, sperrt SJRWS die Anwendungen, für die es bestimmt ist. Sonst wäre eine Anwendung ohne ihre Anmeldung erreichbar. Sie antwortet mit 404, bis die Extension repariert oder entfernt ist. Andere Anwendungen laufen weiter.

Andere Extensions, zum Beispiel ein `MessageBodyWriter`, fallen einzeln aus.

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

Die Klassen `FailedApplicationMessageDTO`, `FailedExtensionMessageDTO` und `FailedResourceMessageDTO` liegen im Paket `org.eclipse.osgitech.sjrws.runtime.dto`. Aufrufer von außen sehen diese Texte nicht.
