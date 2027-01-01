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
| höchstens `maxRequests` gleichzeitig | `RequestLimiter` übernimmt das und die Antwort 503. Beim Stoppen lehnt er neue Requests ab. Gezählt wird, solange `handle` läuft. `maxSuspended` und `suspendTimeout` wendet der Kern an |
| `requestTimeout` für Header, Body und für Clients, die die Antwort nicht abnehmen | `Watchdog` beendet mit einem virtuellen Thread je Server, was zu lange dauert, falls der Webserver dafür kein Zeitlimit hat |
| setzt die Antwort `Connection: close`, die Verbindung danach schließen | der Kern verlangt das bei jedem 400, weil das Ende eines solchen Requests nicht feststeht |
| nach einer Antwort mit `Connection: close` weiterlesen, was der Client noch sendet, und es verwerfen (`lingers()` liefert `true`) | `Lingering`. Wer mit ungelesenen Bytes schließt, setzt die Verbindung zurück, und der Client verliert die Antwort. Kann der Webserver das nicht, bleibt es bei `false`: der Kern verwirft den Rest dann vor der Antwort |
| `rawPath()` unverändert liefern | der Kern prüft und normalisiert |
| `flush()` sendet bis zum Client | wichtig für Event-Streams |
| `abort()` beendet die Verbindung, auch während ein anderer Thread schreibt | der Client muss eine unvollständige Antwort erkennen |
| `suspend()`: Antwort kommt später oder von einem anderen Thread | nur nötig, wenn der Server das wissen muss |
| `onDisconnect(listener)`: den Listener einmal aufrufen, wenn der Client die Verbindung schließt, bevor die Antwort fertig ist | wird nach `suspend()` aufgerufen. Der Listener blockiert nicht und darf aus einem I/O-Thread kommen. Rückgabe `true` nur, wenn der Transport es auch bemerkt, während nichts geschrieben wird. Bei `false` beendet der Kern wartende Requests mit ihrem Zeitlimit und schreibt in stille Event-Streams Kommentarzeilen |
| `commit(status, headers, length)`: `length` ist die Länge des Bodys, `0` für einen leeren Body mit `Content-Length: 0`, `-1` für unbekannt | bei `Exchange.NO_BODY` (Antwort auf `HEAD`, Status 1xx, 204, 304) die Header unverändert senden: kein Body, kein eigenes `Content-Length` oder `Transfer-Encoding`. Nur dann enthalten die Header ein `Content-Length`, falls die Länge bekannt ist |
| `sslSession()`: die TLS-Sitzung der Verbindung | nur mit TLS. Daraus liest der Kern das geprüfte Client-Zertifikat für `SecurityContext` und die Request-Property, siehe [TLS](./tls#client-zertifikate-in-der-anwendung). Ein Transport ohne `SSLSession` überschreibt `clientCertificates()`. Nie den Inhalt eines Headers liefern |
| vor dem Schließen der Verbindungen in `stop()` wartende Requests und Event-Streams beenden | `RequestLimiter.awaitIdle` ruft dafür `RequestHandler.endSuspended` auf und wartet auf ihre Antworten |
| `stop()` lässt weder Threads noch Ports zurück | |

`createEndpoint` ist optional und liefert einen Endpunkt für einen Server, den jemand anderes gestartet hat.

**Bekannt gemacht** wird der Transport in OSGi als Service vom Typ `ServerTransport`, sonst über `META-INF/services/org.gecko.sjrws.server.transport.ServerTransport`.

**Prüfen** lässt er sich mit den gemeinsamen Tests aus `org.gecko.sjrws.server.tests`. Alle mitgelieferten Transporte bestehen sie:

```xml
<plugin>
  <artifactId>maven-surefire-plugin</artifactId>
  <configuration>
    <dependenciesToScan>
      <dependency>org.geckoprojects.sjrws:org.gecko.sjrws.server.tests</dependency>
    </dependenciesToScan>
  </configuration>
</plugin>
```

Das Modul wird nicht veröffentlicht, sondern gehört zum Quellcode.

### Unterschiede der mitgelieferten Transporte

Alle bestehen dieselben Tests. Wo HTTP Spielraum lässt oder der Webserver selbst antwortet, bevor SJRWS den Request sieht, verhalten sie sich verschieden:

| Fall | `server.jdk` | `server.jetty` | `server.netty` |
|---|---|---|---|
| Request, den der Webserver nicht lesen kann | 400 mit einer kurzen englischen Seite des JDK, ohne die Header aus [Sicherheit](./security). Sie nennt den Fehler und manchmal eine Java-Exception, aber keine Daten der Anwendung | 400 ohne Body | 400 ohne Body |
| Header größer als `sjrws.max.header.size` | Verbindung wird ohne Antwort geschlossen | 431 | 431 |
| Client nimmt die Antwort nicht ab | Ende nach `sjrws.request.timeout` | Ende nach `sjrws.idle.timeout` | Ende nach `sjrws.request.timeout` |
| Client schließt die Verbindung, während sein Request wartet oder sein Event-Stream schweigt | wird erst beim Schreiben bemerkt | wie `server.jdk`. Nur einen Reset des Streams mit HTTP/2 an einem eigenen Jetty meldet Jetty sofort | wird sofort bemerkt, solange der Client nicht schon den nächsten Request geschickt hat |
| `HEAD` für eine Antwort unbekannter Länge | weder `Content-Length` noch `Transfer-Encoding` | `Transfer-Encoding: chunked` | weder `Content-Length` noch `Transfer-Encoding` |
| HTTP/1.0 | Verbindung endet nach der Antwort, außer mit `Connection: keep-alive` und bekannter Länge | wie `server.jdk` | Verbindung endet immer nach der Antwort |
| andere Version als HTTP/1.x, etwa `HTTP/9.9` | wird wie HTTP/1.1 behandelt | 505 | 505 |
| `Expect` mit anderem Wert als `100-continue` | wird ignoriert | 417 | wird ignoriert |
| `Expect: 100-continue`, die Anwendung liest den Body nicht | sendet `100 Continue` und liest den Body | Antwort mit `Connection: close` | Antwort mit `Connection: close` |
| Trailer nach dem letzten Chunk | 500 | werden ignoriert | werden ignoriert |
| ungültige Chunk-Größe | 400 | 400 | Verbindung wird ohne Antwort geschlossen |
| Header über mehrere Zeilen (obs-fold) | wird zusammengefügt | 400 | wird zusammengefügt |
| `OPTIONS *` | 404 | 400 | 400 |
| `CONNECT` | Verbindung wird ohne Antwort geschlossen | 405 | 400 |

Meldet ein `Content-Length` einen zu großen Body, kommt 413 auf allen Transporten erst, wenn der Body da ist oder `sjrws.request.timeout` abläuft. Bis zu einer Grenze wird er gelesen, damit der Client die Antwort sieht.

Liest die Anwendung den Body eines Requests nicht, überspringt ihn der Kern bis zum Doppelten von `sjrws.max.entity.size`, höchstens 4 MiB. Ist er größer, trägt die Antwort `Connection: close`, damit der Client die Verbindung nicht für den nächsten Request nimmt. Das gilt für jeden Status. Beginnt die Antwort, bevor sie vollständig ist (mehr als 8 KiB oder ein `StreamingOutput`), und hat die Anwendung bis dahin nichts vom Body gelesen, kommt `Connection: close` ohne Überspringen, denn sie könnte ihn noch lesen.

Nach einer Antwort mit `Connection: close` lesen Netty, Jetty und Servlet weiter, was der Client noch sendet, und verwerfen es: bis der Request vollständig ist, der Client schließt, die Zeit für den Request abläuft oder 64 MiB gelesen sind. Der Client bekommt die Antwort also sofort und kann zu Ende senden. Jetty und Servlet beenden eine Antwort ohne Länge vorher und lesen danach nur, solange der Client ohne Pause sendet. Der Webserver des JDK schließt die Verbindung mit der Antwort, deshalb verwirft der Kern dort den Rest vor der Antwort: sie kommt erst, wenn der Client fertig ist. Sendet der Client mehr oder länger, wird die Verbindung zurückgesetzt, und er sieht die Antwort nur, wenn er sie trotz des gescheiterten Sendens liest.

In einem Servlet-Container gilt, was der Container tut.

Die virtuellen Threads für Requests brauchen keine eigenen Plattform-Threads. Diese hier startet der jeweilige Webserver, und `stop()` beendet sie:

| Transport | Plattform-Threads | Wozu |
|---|---|---|
| `server.jdk` | `HTTP-Dispatcher` | nimmt Verbindungen an und wartet auf Requests |
| | `idle-timeout-task`, `req-rsp-timeout-task` | Timer des JDK für unbenutzte Verbindungen und für `sjrws.request.timeout` |
| `server.jetty` | `Scheduler-…` | Zeitlimits von Jetty |
| | `jetty-virtual-thread-pool-keepalive` | gehört zum Thread-Pool von Jetty |
| `server.netty` | `sjrws-netty-…` | die beiden I/O-Threads, oder so viele, wie `sjrws.netty.threads` angibt |

Der Server hält die JVM nicht am Leben: `SeBootstrap` und das Whiteboard starten ihn in einem virtuellen Thread, deshalb sind die Threads des Webservers Daemons. Wie das Hauptprogramm wartet und welche Threads es sonst gibt, steht unter [Threads und Grenzen](./threads).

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

Antwortet ein Server, ohne den Body zu lesen, und setzt die Verbindung zurück, scheitert das Senden. Die Transporte Apache und Netty lesen danach die Antwort und liefern sie. Die HTTP-Clients des JDK und von Jetty verwerfen eine Antwort, die sie beim Scheitern noch nicht gelesen haben: dort bleibt es bei der `ProcessingException`.

Das Modul `client.tests` enthält die Tests, die jeder Client-Transport bestehen muss.
