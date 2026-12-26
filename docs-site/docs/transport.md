# Eigene Transporte

Server und Client kennen HTTP nur über je eine kleine Schnittstelle. Ein weiterer Webserver oder Client, zum Beispiel Apache HttpClient, ist ein eigenes Bundle.

## Server

```java
public final class MyTransport implements ServerTransport {
	@Override
	public Connector start(RequestHandler handler, ServerOptions options) throws IOException { … }
}
```

Für jeden Request erzeugt der Transport ein `Exchange` und ruft `handler.handle(exchange)` in einem virtuellen Thread auf.

| Pflicht des Transports | Hilfe |
|---|---|
| alle Werte aus `ServerOptions` anwenden | |
| höchstens `maxRequests` gleichzeitig | `RequestLimiter` übernimmt das und die Antwort 503 |
| `rawPath()` unverändert liefern | der Kern prüft und normalisiert |
| `flush()` sendet bis zum Client | wichtig für Event-Streams |
| `abort()` beendet die Verbindung, auch während ein anderer Thread schreibt | der Client muss eine unvollständige Antwort erkennen |
| `suspend()`: Antwort kommt später oder von einem anderen Thread | nur nötig, wenn der Server das wissen muss |
| `stop()` lässt weder Threads noch Ports zurück | |

`createEndpoint` ist optional und liefert einen Endpunkt für einen Server, den jemand anderes gestartet hat.

**Bekannt gemacht** wird der Transport in OSGi als Service vom Typ `ServerTransport`, sonst über `META-INF/services/org.eclipse.osgitech.sjrws.server.transport.ServerTransport`.

**Prüfen** lässt er sich mit den gemeinsamen Tests aus `org.eclipse.osgitech.sjrws.server.tests`. Alle mitgelieferten Transporte bestehen sie:

```xml
<plugin>
  <artifactId>maven-surefire-plugin</artifactId>
  <configuration>
    <dependenciesToScan>
      <dependency>org.geckoprojects.sjrws:org.eclipse.osgitech.sjrws.server.tests</dependency>
    </dependenciesToScan>
  </configuration>
</plugin>
```

Das Modul wird nicht veröffentlicht, sondern gehört zum Quellcode.

## Client

```java
public final class MyClientTransport implements ClientTransport {
	@Override
	public String name() { return "my"; }

	@Override
	public Connector connect(ClientOptions options) { … }
}
```

`Connector.send` überträgt einen Request, wartet auf die Header und liefert den Body als Stream. Er darf keinen Redirects folgen, keine Cookies speichern und muss Zertifikat und Hostnamen prüfen. Ausgewählt wird der Transport mit `sjrws.client.transport`. Verschwindet er in OSGi, schließt der Client alle seine Verbindungen, bevor der Service zurückgegeben wird. Der Transport muss sie nicht selbst verwalten.

Das Modul `client.tests` enthält die Tests, die jeder Client-Transport bestehen muss.
