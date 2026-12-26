# Konfiguration

Alles hat einen Standardwert. Ist eine Zahl ungültig oder außerhalb ihres Bereichs, startet der Server nicht. Der Wert wird nicht stillschweigend ersetzt.

## Server

| Eigenschaft | Standard | Bedeutung |
|---|---|---|
| `sjrws.host` | `localhost` | Adresse, an der der Server lauscht. `0.0.0.0` für alle |
| `sjrws.port` | `8080` | `0` wählt einen freien Port |
| `sjrws.allowed.hosts` | siehe unten | erlaubte Namen im `Host`-Header, `*` für alle |
| `sjrws.max.entity.size` | `1048576` | größter Body in Bytes, darüber 413 |
| `sjrws.max.header.size` | `32768` | alle Header zusammen in Bytes |
| `sjrws.max.requests` | `64` | gleichzeitig bearbeitete Requests. Weitere warten bis zu einer Sekunde, dann gibt es 503 |
| `sjrws.max.suspended` | `64` | Requests, die ohne Thread auf ihre Antwort warten, und Event-Streams zusammen. Weitere bekommen 503 mit `Retry-After`, `0` lässt keine zu. Siehe [unten](#wartende-requests-und-event-streams) |
| `sjrws.suspend.timeout` | `60` | Sekunden, nach denen ein wartender Request ohne eigenes Zeitlimit 503 bekommt, `0` für kein Limit |
| `sjrws.max.connections` | `256` | offene Verbindungen |
| `sjrws.request.timeout` | `30` | Sekunden, bis ein Request mit Headern und Body ganz empfangen sein muss. Genauso lange wartet der Server auf einen Client, der die Antwort nicht abnimmt. Danach schließt er die Verbindung |
| `sjrws.idle.timeout` | `30` | Sekunden, die eine unbenutzte Verbindung offen bleibt |
| `sjrws.shutdown.timeout` | `5` | Sekunden, die laufende Requests beim Stoppen noch bekommen. Neue Requests werden in dieser Zeit abgelehnt. Wartende Requests bekommen sofort 503, Event-Streams werden beendet |
| `sjrws.netty.threads` | `1` | nur `server.netty`: Anzahl der I/O-Threads. Einer reicht, weil die Requests in virtuellen Threads laufen |
| `sjrws.security.headers` | `true` | setzt die Header aus [Sicherheit](./sicherheit) |
| `sjrws.session.shared` | `false` | nur im Servlet Whiteboard: alle Anwendungen teilen sich die [Sessions](./osgi#sessions) |
| `sjrws.tls.*` | aus | siehe [TLS](./tls) |

::: warning Nur vom selben Rechner erreichbar
In der Voreinstellung lauscht der Server auf `localhost`. **In einem Container ist er damit von außen nicht erreichbar**, auch wenn der Port freigegeben ist. Für Zugriffe aus dem Netz setzt man `sjrws.host=0.0.0.0`. Beim Start steht im Log, wenn der Server nur lokal erreichbar ist.
:::

Lauscht der Server nur auf Loopback, sind im `Host`-Header nur `localhost`, `127.0.0.1`, `[::1]` und die eingestellte Adresse erlaubt. Das schützt vor DNS-Rebinding. Es zählt die Adresse und nicht ihre Schreibweise: auch `127.0.0.2`, `0:0:0:0:0:0:0:1` oder ein Name, der auf eine solche Adresse zeigt, sind Loopback. Ein Request mit einem anderen Namen bekommt 421. Steht ein Reverse Proxy auf demselben Rechner davor, gehört der öffentliche Name in `sjrws.allowed.hosts`.

In einem Servlet-Container entscheidet der Container über Adresse, Verbindungen, Zeitlimits, die Größe der Header und TLS. Der `Host`-Header wird dort nur geprüft, wenn `sjrws.allowed.hosts` gesetzt ist. Im Servlet Whiteboard von OSGi meldet `server.servlet` ein Servlet mit dem Muster `/*` im Standard-Kontext an, das Requests ohne passende Anwendung mit 404 beantwortet, und je Anwendung einen eigenen Kontext. Die Namen der Servlets und Kontexte beginnen mit `sjrws.` und sind je Whiteboard eindeutig.

### Wartende Requests und Event-Streams

Ein Request mit `@Suspended AsyncResponse`, eine Methode, die eine `CompletionStage` zurückgibt, und ein Event-Stream (SSE) brauchen keinen Thread, solange sie warten. Sie zählen deshalb nicht zu `sjrws.max.requests`, sobald ihre Methode zurückgekehrt ist. Wenige Clients, die lange warten, halten so die übrigen Requests nicht auf. Damit beliebig viele von ihnen nicht den Speicher füllen, haben sie mit `sjrws.max.suspended` eine eigene Grenze. Ist sie erreicht, wird die Methode nicht aufgerufen, der Client bekommt 503 mit `Retry-After: 1`, und im Log steht das einmal als `WARNING`. Gleichzeitig offen sind also höchstens `sjrws.max.requests` + `sjrws.max.suspended` Requests.

Eine Anwendung, die eine `AsyncResponse` nie fortsetzt oder eine `CompletionStage` nie abschließt, würde Request und Verbindung für immer halten. Nach `sjrws.suspend.timeout` Sekunden bekommt der Client deshalb 503, und im Log steht eine `WARNING` mit der Methode. Ein `TimeoutHandler` wird wie bei jedem Zeitlimit gefragt. Setzt die Anwendung mit `AsyncResponse.setTimeout` ein eigenes Zeitlimit, gilt nur dieses, auch `setTimeout(0, …)` für keines. Für Event-Streams gibt es kein Zeitlimit.

Schließt der Client die Verbindung, während sein Request wartet, wird der Request beendet: `ConnectionCallback` und `CompletionCallback` werden aufgerufen, `resume` liefert danach `false`, und alles, was der Request hielt, wird freigegeben. Ein Event-Stream wird geschlossen, `SseEventSink.isClosed()` liefert `true`. Sofort bemerkt das nur `server.netty`. Der Server des JDK, Jetty und die üblichen Servlet-Container lesen eine Verbindung nicht, während ihr Request bearbeitet wird, und erfahren es erst beim Schreiben. Dort endet ein wartender Request spätestens mit seinem Zeitlimit, und in einen Event-Stream ohne Events schreibt SJRWS alle `sjrws.idle.timeout` Sekunden eine Kommentarzeile, die Clients ignorieren. Schlägt das fehl, ist der Stream beendet.

### Ohne OSGi

```java
SeBootstrap.Configuration configuration = SeBootstrap.Configuration.builder()
		.host("0.0.0.0").port(8080).rootPath("api")
		.property("sjrws.max.entity.size", 10_000_000)
		.build();
SeBootstrap.start(App.class, configuration);
```

### Mit OSGi

Dieselben Namen stehen in der Konfiguration mit der PID `org.eclipse.osgitech.sjrws.whiteboard`, siehe [Whiteboard](./osgi).

## Client

| Eigenschaft | Standard | Bedeutung |
|---|---|---|
| `sjrws.client.connect.timeout` | `10000` | Millisekunden |
| `sjrws.client.read.timeout` | `30000` | Millisekunden bis zu den Headern der Antwort, danach für jedes einzelne Warten auf Daten des Bodys. `0` für kein Limit |
| `sjrws.client.min.data.rate` | `256` | Bytes je Sekunde, die der Body einer Antwort mindestens liefern muss, `0` für kein Limit. Gilt nicht für Event-Streams |
| `sjrws.client.total.timeout` | `0` | Millisekunden vom Senden bis zum vollständig gelesenen Body, `0` für kein Limit. Gilt nicht für Event-Streams |
| `sjrws.client.max.entity.size` | `8388608` | größter Body einer Antwort in Bytes, den der Client im Speicher sammelt |
| `sjrws.client.proxy` | keiner | `host:port` |
| `sjrws.client.transport` | siehe unten | `jdk`, `apache`, `jetty` oder `netty` |
| `sjrws.client.shutdown.timeout` | `5` | Sekunden, nur in OSGi: so lange warten das Abmelden einer Extension und das Ersetzen eines Clients auf laufende Aufrufe |
| `sjrws.client.tls.*` | JDK | siehe [TLS](./tls) |

```java
Client client = ClientBuilder.newBuilder()
		.connectTimeout(2, TimeUnit.SECONDS)
		.property("sjrws.client.proxy", "proxy.example.com:3128")
		.build();
```

Werte aus den Methoden des Builders haben Vorrang. Der Client folgt keinen Redirects und speichert keine Cookies.

### Grenzen für Antworten

Ein Server kann mehr schicken, als in den Speicher passt, oder nie fertig werden. Deshalb gilt:

- `sjrws.client.max.entity.size` begrenzt alles, was der Client selbst sammelt: `readEntity(String.class)`, `byte[]`, JSON und jeden anderen Typ, außerdem `bufferEntity()`. Ist der Body größer, gibt es eine `ProcessingException`, und die Verbindung wird geschlossen. Kündigt der Server mit `Content-Length` schon mehr an, wird nichts davon gelesen. Was die Anwendung selbst als `InputStream` oder `Reader` liest, hat keine Grenze.
- Wirft ein Aufruf wie `get(String.class)` wegen des Status eine `WebApplicationException`, enthält deren Response höchstens die ersten 64 KiB des Bodys, und nur das, was innerhalb des Read-Timeouts ankommt. Der Rest wird verworfen.
- Der Read-Timeout begrenzt nur jedes einzelne Warten. Gegen einen Server, der alle paar Sekunden ein Byte schickt und den Aufruf so offen hält, gibt es `sjrws.client.min.data.rate`: Liefert der Body weniger als so viele Bytes je Sekunde, wird der Aufruf mit einer `ProcessingException` beendet. Gezählt wird nur die Zeit, in der der Client auf den Server wartet, und erst, wenn diese Wartezeit den Read-Timeout überschreitet (ohne Read-Timeout 30 Sekunden). Ein großer Download, der vorankommt, läuft also beliebig lange, und eine Anwendung, die selbst langsam liest, wird nicht beendet. Wer einen Stream liest, der absichtlich nur selten wenige Bytes liefert, setzt den Wert auf `0` oder nutzt Server-Sent Events.
- `sjrws.client.total.timeout` begrenzt zusätzlich die gesamte Dauer. Es ist nicht voreingestellt, weil es auch große Downloads beenden würde.
- Eine Antwort mit mehreren verschiedenen `Content-Length` wird abgelehnt.
- Methode und Header-Namen eines Requests müssen Token nach RFC 9110 sein, Header-Werte dürfen keine Steuerzeichen und keine Zeichen jenseits von ISO-8859-1 enthalten. Sonst wird der Request nicht gesendet.

Eine Response hält ihre Verbindung, bis ihr Body gelesen oder sie geschlossen ist. Deshalb gehört jede Response in ein `try`-with-resources. Vergisst die Anwendung das, räumt der Client die Verbindung auf, sobald der Garbage Collector die Response verworfen hat, spätestens bei `Client.close()`.

Für Entities, die als Stream gesendet werden (`InputStream`, `StreamingOutput`, `File`), benutzt der Client eigene virtuelle Threads. Ein mit `executorService(...)` übergebener Executor wird nur für die asynchronen Aufrufe der Anwendung benutzt, er darf also beliebig klein sein.

Schlägt ein Request fehl, sagt die Meldung der `ProcessingException` bei jedem Transport dasselbe: was passiert ist, ob der Request den Server erreicht haben kann und was zu prüfen ist. Die Exception des HTTP-Clients ist die Ursache (`getCause()`).

Ein `SseEventSource` meldet Fehler über `onError`. Bei `503` mit `Retry-After` wartet er so lange wie verlangt, höchstens eine Stunde, und danach wieder mit dem eingestellten Abstand.

### Transporte

Der Client braucht genau wie der Server einen Transport. Jeder ist ein eigenes Bundle:

| Modul | Name | Wann | Weitere Bibliotheken |
|---|---|---|---|
| `client.jdk` | `jdk` | der Normalfall, auch HTTP/2 | keine |
| `client.apache` | `apache` | braucht keinen eigenen I/O-Thread | Apache HttpClient 5 (in OSGi enthalten) und SLF4J |
| `client.jetty` | `jetty` | Jetty ist schon vorhanden | Jetty Client, in OSGi dazu die Bundles `jetty-compression-common` und `jetty-compression-gzip` |
| `client.netty` | `netty` | Netty ist schon vorhanden | Netty |

Alle außer `jdk` sprechen nur HTTP/1.1.

Schickt ein Server nach seiner Antwort weitere Daten, schließen alle Transporte die Verbindung, statt die Daten für die nächste Antwort zu halten. `apache` bemerkt das bei TLS nur, wenn die Daten zusammen mit der Antwort angekommen sind.

- Ist nur ein Transport da, wird er benutzt. Bei mehreren gilt `jdk`, wenn nichts anderes eingestellt ist.
- Fehlt der eingestellte Transport, funktioniert der Client nicht, und die Meldung nennt die vorhandenen. Er weicht nicht stillschweigend auf einen anderen aus.

## Einstellungen des JDK-Servers

Der Server des JDK kennt einige Grenzen nur als System Property und liest sie einmal je Prozess. `server.jdk` setzt sie aus der ersten Konfiguration, wenn sie noch nicht gesetzt sind:

| Eigenschaft | System Property des JDK |
|---|---|
| `sjrws.request.timeout` | `sun.net.httpserver.maxReqTime` |
| `sjrws.idle.timeout` | `sun.net.httpserver.idleInterval` |
| `sjrws.max.connections` | `jdk.httpserver.maxConnections` |
| `sjrws.max.header.size` | `sun.net.httpserver.maxReqHeaderSize` |

- Ein zweiter Server im selben Prozess und jede spätere Änderung der Konfiguration laufen mit den Werten des ersten. Weicht ein Wert ab, steht beim Start eine Warnung im Log, die ihn und die System Property nennt. Abhilfe: die System Properties beim Start der JVM setzen. Wer mehrere Server mit verschiedenen Grenzen in einem Prozess braucht, nimmt Jetty oder Netty.
- Die Properties bleiben nach dem Stoppen gesetzt, weil das JDK sie nicht noch einmal liest. So erfährt der nächste Server, was wirklich gilt.
- Die Zahl der Header begrenzt das JDK selbst auf 200 (`sun.net.httpserver.maxReqHeaders`). Dafür gibt es keine Einstellung in SJRWS, auf den anderen Transporten begrenzt allein `sjrws.max.header.size`.
- Die Zeit für einen Client, der die Antwort nicht abnimmt, überwacht `server.jdk` selbst. Sie gilt je Server.
