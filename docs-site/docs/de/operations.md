# Betrieb

Diese Seite führt in der Reihenfolge der Arbeit durch den Betrieb: Bundles wählen, konfigurieren, prüfen, ob es läuft, Meldungen deuten, Fehler beheben, in Produktion gehen. Sie nennt Einstellungen nur beim Namen. Standardwerte, Bereiche und Gründe stehen allein unter [Konfiguration](./configuration), das Verhalten des Whiteboards unter [Whiteboard](./osgi) und [Fehler finden](./troubleshooting), TLS unter [TLS](./tls). Die Texte der Log-Meldungen sind wörtlich aus dem Code zitiert, damit man nach ihnen suchen kann.

## Voraussetzungen

Für alle Varianten in OSGi:

| Was | Anforderung der Bundles | Zum Beispiel |
|---|---|---|
| Java | 25 (`osgi.ee`) | |
| OSGi Framework | `org.osgi.framework` 1.10 | `org.apache.felix.framework` 8.1 |
| Declarative Services | 1.5 (`osgi.extender=osgi.component`) | `org.apache.felix.scr` 2.2 mit `org.osgi.service.component` 1.5 |
| ConfigurationAdmin | für den Server und für benannte Clients | `org.apache.felix.configadmin` 1.10 |
| Jakarta REST API | `jakarta.ws.rs` ab 4.0, unter 6 | `jakarta.ws.rs-api` 4.0.0. 5.0 braucht zusätzlich die CDI-API als Bundle |
| Promises | `org.osgi.util.promise` 1.3, `org.osgi.util.function` 1.1 | die gleichnamigen Bundles |

Das Bundle `org.osgi.service.jakartars` 2.0.0 wird **nicht** installiert. Die Pakete `org.osgi.service.jakartars.*` exportieren `whiteboard` und `client` selbst, und das veröffentlichte API-Bundle lässt sich mit Jakarta REST 4 nicht auflösen.

Die OSGi-Tests des Projekts laufen mit der Framework-Eigenschaft `org.osgi.framework.bootdelegation=sun.*,com.sun.*`.

## Varianten {#varianten}

Alle Bundles heißen `org.gecko.sjrws.<Modul>`, die groupId ist `org.geckoprojects.sjrws`.

| Variante | Bundles von SJRWS | Weitere Bundles |
|---|---|---|
| Eigener Server mit dem JDK | `common`, `server`, `whiteboard`, `server.jdk` | keine. Benutzt `com.sun.net.httpserver` des JDK (Modul `jdk.httpserver`) |
| Eigener Server mit Jetty | `common`, `server`, `whiteboard`, `server.jetty` | Jetty 12.1: `jetty-server` mit `jetty-http`, `jetty-io`, `jetty-util` |
| Eigener Server mit Netty | `common`, `server`, `whiteboard`, `server.netty` | Netty 4.2: `netty-codec-http` und was es braucht. `io.netty.channel.epoll` ist optional |
| Servlet Whiteboard | `common`, `server`, `whiteboard`, `server.servlet` | ein Servlet Whiteboard 2.0 (`osgi.implementation=osgi.http`) mit Servlet API 6.1, zum Beispiel `org.apache.felix.http.jetty12` 2.0 mit `org.apache.felix.http.servlet-api` 6.1 |
| Nur Client | `common`, `client` und ein Transport: `client.jdk`, `client.apache`, `client.jetty` oder `client.netty` | je Transport, siehe [Transporte](./configuration#transporte) |

Dazu nach Bedarf:

| Bundle | Wozu | Weitere Bundles |
|---|---|---|
| `client` und ein Client-Transport | Clients als Service neben dem Server | |
| `json.nano` | JSON für Maps, Listen und einfache Werte | `nanojson` 1.10 |
| `json.b` | JSON für eigene Klassen | `jakarta.json-api` 2.1, `jakarta.json.bind-api` 3.0 und eine Implementierung, siehe [JSON](./json) |
| `inject` | [OSGi-Services mit `@Inject`](./inject) | `jakarta.inject-api` 2.0 |
| `codec` | [EMF-Objekte](./json#emf) | EMF und Fennec Codec |

Jetty und Felix HTTP Jetty brauchen in den Testläufen des Projekts zusätzlich `org.apache.aries.spifly.dynamic.bundle`.

Es wird genau ein `ServerTransport` benutzt. Sind mehrere installiert, gewinnt der mit dem höchsten `service.ranking`, siehe [Whiteboard](./osgi#den-server-starten). Im Betrieb installiert man deshalb nur einen.

### Eigener Server

Für `server.jdk`, `server.jetty` und `server.netty` gleich. Die Konfiguration ist Pflicht, sie darf leer sein.

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.host": "0.0.0.0",
    "sjrws.port:Integer": 8080
  }
}
```

Ohne OSGi genügt das Modul des Transports im Klassenpfad:

```java
SeBootstrap.Configuration configuration = SeBootstrap.Configuration.builder()
		.host("0.0.0.0").port(8080)
		.build();
SeBootstrap.Instance server = SeBootstrap.start(App.class, configuration).toCompletableFuture().join();
Thread.currentThread().join();
```

Mit TLS, hier mit Client-Zertifikaten:

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.host": "0.0.0.0",
    "sjrws.port:Integer": 8443,
    "sjrws.tls.keystore": "/etc/sjrws/server.p12",
    "sjrws.tls.keystore.password.file": "/etc/sjrws/password",
    "sjrws.tls.truststore": "/etc/sjrws/clients.p12",
    "sjrws.tls.truststore.password.file": "/etc/sjrws/password",
    "sjrws.tls.client.auth": "mandatory"
  }
}
```

### Servlet Whiteboard

Adresse, Port und TLS gehören dem Servlet-Container, hier Apache Felix HTTP. `sjrws.host` und `sjrws.port` haben keine Wirkung. Mit einer `sjrws.tls.*`-Eigenschaft startet das Whiteboard nicht, damit niemand TLS oder Client-Zertifikate für eingeschaltet hält, die der Container nicht verlangt. TLS und Client-Zertifikate konfiguriert man im Container, bei Apache Felix HTTP mit `org.apache.felix.https.*`. Die Anwendung liest das geprüfte Zertifikat wie gewohnt aus `HttpServletRequest.getAttribute("jakarta.servlet.request.X509Certificate")`.

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.context.path": "rest"
  }
}
```

Die Adresse entsteht aus `osgi.http.endpoint` des `HttpServiceRuntime` und `sjrws.context.path`. Veröffentlicht der Container keine Adresse, etwa weil der Rechner außer Loopback kein Netz hat (Apache Felix HTTP nennt keine Loopback-Adressen), bedient er die Anwendungen trotzdem: `osgi.jakartars.endpoint` ist dann leer und wird gefüllt, sobald es eine Adresse gibt. Solange es gar keinen `HttpServiceRuntime` gibt, gibt es keinen `JakartarsServiceRuntime`. Den Pfad vor den Anwendungen (bei Apache Felix HTTP `org.apache.felix.http.context_path`, dazu der Pfad eines mit `osgi.http.whiteboard.context.select` gewählten fremden Kontexts) erfährt SJRWS vom Container selbst, sobald dieser das erste Servlet aufnimmt. Er stimmt deshalb auch ohne veröffentlichte Adresse. Gibt es mehrere Servlet Whiteboards, liegen die Servlets ohne weitere Angabe in allen, und `osgi.jakartars.endpoint` nennt die Adressen aller. `osgi.http.whiteboard.target` in derselben Konfiguration wählt eines oder mehrere aus, und nur deren Adressen werden veröffentlicht. Passt der Filter auf keines, startet das Whiteboard erst, wenn ein passendes erscheint. Der Filter gilt für die Service Properties des `HttpServiceRuntime`, bei Apache Felix HTTP ist `id` der Wert von `org.apache.felix.http.runtime.init.id`:

```json
{
  "org.gecko.sjrws.whiteboard": {
    "sjrws.context.path": "rest",
    "osgi.http.whiteboard.target": "(id=demowb)"
  }
}
```

Ohne OSGi trägt man `RestServlet` in die `web.xml` ein, siehe [Erste Schritte](./getting-started#servlet-container). Einstellungen sind dort Init-Parameter:

```xml
<init-param>
  <param-name>sjrws.max.entity.size</param-name>
  <param-value>65536</param-value>
</init-param>
```

### Nur Client

Der Standard-Client `.default` braucht keine Konfiguration und keinen ConfigurationAdmin. Er ist da, sobald ein Transport installiert ist. Jeder weitere Client ist eine Konfiguration der Factory-PID:

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.client~broker": {
    "sjrws.client.read.timeout:Integer": 5000,
    "sjrws.client.tls.truststore": "/etc/sjrws/broker.p12",
    "sjrws.client.tls.truststore.password.file": "/etc/sjrws/password"
  }
}
```

```java
@Reference(target = "(osgi.jakartars.client.name=broker)")
private Client client;
```

Ohne OSGi:

```java
Client client = ClientBuilder.newBuilder()
		.readTimeout(5, TimeUnit.SECONDS)
		.property("sjrws.client.tls.truststore", "/etc/sjrws/broker.p12")
		.property("sjrws.client.tls.truststore.password.file", "/etc/sjrws/password")
		.build();
```

Mehr dazu unter [Clients und Client-Bindung](./osgi-client).

## Features {#features}

Für jede Variante gibt es eine Feature-Datei nach der OSGi-Spezifikation „Feature Service“, wie sie der [OSGi Feature Launcher](https://github.com/eclipse-osgi-technology/feature-launcher) installiert. Der Build veröffentlicht sie als Artefakte des Moduls `org.gecko.sjrws.features` mit dem Typ `json`:

| Classifier | Inhalt | Braucht außerdem |
|---|---|---|
| `servlet-whiteboard` | Whiteboard auf einem vorhandenen Servlet Whiteboard | Declarative Services, ein Servlet Whiteboard mit Servlet-API 6 |
| `server-jdk` | Whiteboard mit eigenem Server auf dem JDK | Declarative Services |
| `client` | nur der Client mit dem HTTP-Client des JDK | Declarative Services |
| `json-nano` | kleines JSON für Server und Client, als Zusatz | eines der anderen Features |
| `inject` | OSGi-Services mit `@Inject`, als Zusatz | ein Feature mit Whiteboard |
| `launch-jdk` | alles zum Starten: `server-jdk`, `json-nano`, Declarative Services und Configuration Admin von Apache Felix | nur ein Framework |

Die Koordinaten sind `org.geckoprojects.sjrws:org.gecko.sjrws.features:json:<Classifier>:<Version>`. Jede Datei nennt die Bundles von SJRWS in der Version des Builds und die Bibliotheken, die nur SJRWS braucht (`jakarta.ws.rs-api`, `org.osgi.util.promise`, `org.osgi.util.function`). Declarative Services, Configuration Admin und der HTTP-Dienst gehören zur Umgebung und sind in den Features oben nicht enthalten, sie sind deshalb als nicht vollständig markiert (`"complete": false`). Die Konfiguration kommt wie in den Beispielen oben dazu.

Die Ausnahme ist `launch-jdk`: Es ist vollständig und bringt die Konfiguration für Port 8080 mit. Damit startet der Feature Launcher SJRWS ohne weitere Zutaten; auf dem Klassenpfad stehen nur der Launcher und ein Framework:

```
java -cp all.maven.jar:org.apache.felix.framework.jar \
  org.eclipse.osgi.technology.featurelauncher.launch.cli.pico.FeatureLauncherCli \
  -f launch-jdk.json -a file:///pfad/zum/maven-repository
```

Danach antwortet `http://localhost:8080/` mit 404, bis eine Anwendung oder Resource registriert ist. Wer aus den anderen Features ein eigenes baut, braucht für Declarative Services von Apache Felix auch dessen Abhängigkeiten als Bundles (`org.osgi.service.component`, `org.osgi.service.log`, `org.osgi.util.promise`, `org.osgi.util.function`) und für Konfigurationen im Feature den Configuration Admin. Fehlt etwas davon, meldet der Launcher keinen Fehler: Die Bundles sind installiert, aber Declarative Services startet nicht, und SJRWS schreibt keine Zeile. Ohne Configuration Admin bricht der Launcher nach fünf Sekunden ab, weil er die Konfiguration nicht anlegen kann.

## Läuft es?

SJRWS schreibt über `System.Logger`. Ohne weitere Einrichtung landet das in `java.util.logging`, dort heißt `ERROR` `SEVERE` und `DEBUG` `FINE`. Die Namen der Logger sind die Klassennamen und beginnen mit `org.gecko.sjrws`.

**1. Die Zeile beim Start.** Das Whiteboard meldet seine Adressen mit `INFO`:

```
The whiteboard is available at http://localhost:8080/
It can only be reached from this computer or container. For access from the network, set sjrws.host=0.0.0.0
```

Die zweite Zeile erscheint nur, wenn ein eigener Server auf Loopback lauscht. Im Servlet Whiteboard steht in der ersten Zeile die Adresse des Containers mit `sjrws.context.path`. Ohne OSGi gibt es keine Zeile, dort liefert `server.configuration().port()` den Port.

**2. Der Service `JakartarsServiceRuntime`.** Es gibt ihn erst, wenn der Server läuft. Seine Eigenschaft `osgi.jakartars.endpoint` enthält die Adressen als `String[]`. Mit `sjrws.port=0` steht dort der gewählte Port.

```java
@Reference
void setRuntime(JakartarsServiceRuntime runtime, Map<String, Object> properties) {
	String[] endpoints = (String[]) properties.get("osgi.jakartars.endpoint");
}
```

**3. Das DTO.** `runtime.getRuntimeDTO()` zeigt, was erreichbar ist und was nicht:

| Feld | Inhalt |
|---|---|
| `defaultApplication`, `applicationDTOs` | laufende Anwendungen mit ihren Resources und Extensions |
| `failedApplicationDTOs`, `failedResourceDTOs`, `failedExtensionDTOs` | was nicht benutzt wird, mit `failureReason` und bei SJRWS mit einem Text, siehe [Fehler im Programm auslesen](./troubleshooting#fehler-im-programm-auslesen) |

Im gesunden Zustand sind die drei `failed…`-Felder leer. `service.changecount` am Service steigt mit jeder Änderung. Für Clients gibt es dasselbe als `JakartarsClientRuntime`, siehe [Clients](./osgi-client#fehler-finden).

**4. Fehlt der Service,** zeigt `scr:info org.gecko.sjrws.whiteboard.Whiteboard` in der Gogo-Shell, ob die Konfiguration oder ein Transport fehlt.

## Meldungen im Log

Jeder Fehler eines Service steht einmal im Log, wenn er auftritt, und noch einmal, wenn er behoben ist (`The … is available now`). Die Level erklärt [Fehler finden](./troubleshooting).

### Start und Konfiguration

| Meldung | Level | Bedeutung | Was tun |
|---|---|---|---|
| `The whiteboard is available at …` | `INFO` | Der Server läuft unter diesen Adressen | |
| `It can only be reached from this computer or container. …` | `INFO` | Der Server lauscht nur auf Loopback | für Zugriffe aus dem Netz und in jedem Container `sjrws.host=0.0.0.0` setzen |
| `The server cannot be started at http://…, so no application can be reached and there is no JakartarsServiceRuntime. It is tried again until it works, at least every 30 seconds. …` | `ERROR` | Der Port ist belegt, oder die Adresse gibt es auf diesem Rechner nicht. SJRWS versucht es von selbst wieder, erst nach einer Sekunde, dann in wachsenden Abständen | das andere Programm beenden oder `sjrws.port` oder `sjrws.host` ändern. Oft hält nur der vorherige Prozess den Port noch kurz. Die weiteren Versuche stehen nur unter `DEBUG` |
| `The new configuration of org.gecko.sjrws.whiteboard is not valid, the previous one is kept: …` | `ERROR` | Eine geänderte Konfiguration enthält einen ungültigen Wert. Der Server läuft mit der alten weiter | den genannten Wert berichtigen |
| `The HTTP server of the JDK has one set of limits for the whole Java virtual machine, … This server therefore runs with other limits than configured: …` | `WARNING` | nur `server.jdk`: Grenzen gelten je Prozess und sind schon festgelegt | die genannten System Properties beim Start der JVM setzen oder Jetty oder Netty nehmen, siehe [Einstellungen des JDK-Servers](./configuration#einstellungen-des-jdk-servers) |
| `The limits of the HTTP server of the JDK have no effect, because something else in this Java virtual machine has used that server before, …` | `WARNING` | nur `server.jdk`: Etwas anderes war schneller, zum Beispiel ein Java-Agent für Metriken. Langsame Header und die Zahl der Verbindungen sind nicht begrenzt | die genannten System Properties beim Start der JVM setzen oder Jetty oder Netty nehmen |
| `The whiteboard of the configuration org.gecko.sjrws.whiteboard is not started: …` | `WARNING` | nur `server.servlet`: Der Filter in `osgi.http.whiteboard.target` passt auf keinen `HttpServiceRuntime` mit einer Adresse oder ist ungültig, oder die Konfiguration enthält `sjrws.tls.*`. Es gibt keinen `JakartarsServiceRuntime`. Die Meldung erscheint einmal je Ursache | den Filter mit den Service Properties der `HttpServiceRuntime` vergleichen, zum Beispiel `id`. `sjrws.tls.*` entfernen und TLS im Container konfigurieren. Das Whiteboard startet von selbst, sobald ein passender `HttpServiceRuntime` erscheint oder die Konfiguration stimmt |
| `The selected HTTP runtimes have different context paths. …` | `WARNING` | nur `server.servlet`: Die ausgewählten Container haben verschiedene Kontextpfade, veröffentlicht werden nur die Adressen mit dem Pfad des ersten | mit `osgi.http.whiteboard.target` einen Container auswählen oder allen denselben Pfad geben |
| `All applications share their sessions, because sjrws.session.shared is set` und `All applications share the sessions of the context which is selected by osgi.http.whiteboard.context.select` | `INFO` | nur `server.servlet`: gemeinsame Sessions sind eingeschaltet | prüfen, ob das gewollt ist, siehe [Sessions](./osgi#sessions) |
| `sjrws-whiteboard: the update after a change of services was not complete after … seconds, the caller does not wait any longer. …` (auch `sjrws-client-whiteboard`) | `WARNING` | Ein Bundle hat einen Service an- oder abgemeldet und darauf gewartet, dass das Whiteboard die Änderung übernimmt. Das hat länger gedauert als die in der Meldung genannte Zeit. Die Aktualisierung läuft weiter, es geht nichts verloren | nichts, wenn die Meldung nur beim Start oder auf einem langsamen oder ausgelasteten Rechner kommt, zum Beispiel auf einem kleinen Gerät oder einem emulierten Prozessor. Im normalen Betrieb: Ein Request benutzt den Service so lange, oder ein Service-Listener wartet auf eine Sperre, die der anmeldende Thread hält |
| `sjrws-whiteboard: the update after a change of services or of the configuration was aborted, …` (auch `sjrws-client-whiteboard`) | `ERROR` | Ein Fehler in SJRWS. Bis zur nächsten Änderung können Änderungen fehlen. Ein Service oder eine Konfiguration, die nicht funktioniert, wird einzeln gemeldet und führt nicht dazu | bitte mit dem Stacktrace melden |

### Anwendungen, Resources und Extensions

Die Meldungen haben die Form `The <Art> "<Name>" (service <ID>, bundle <Bundle>) is not available: <Grund>`. Derselbe Grund steht im DTO.

| Grund | Level | Bedeutung | Was tun |
|---|---|---|---|
| `it is locked, because it would run without the extension …, which cannot be used: … Repair or remove this extension.` | `ERROR` | Eine Anwendung ist gesperrt, weil ein Filter oder Feature für sie nicht benutzt werden kann. Sie antwortet mit 404 | die genannte Extension reparieren oder entfernen, siehe [Gesperrte Anwendungen](./troubleshooting#gesperrte-anwendungen) |
| `it cannot be set up: …` | `WARNING` | Der Service wirft beim Einrichten eine Exception, sie ist angehängt | die Ursache im Bundle des Service beheben |
| `the service cannot be obtained` | `WARNING` | Das Framework liefert den Service nicht, etwa weil seine Komponente nicht aktiv wird | die Komponente mit `scr:info` prüfen |
| `the filter … is not valid: …` | `WARNING` | Ein Filter in `osgi.jakartars.application.select`, `osgi.jakartars.extension.select` oder `osgi.jakartars.whiteboard.target` ist kein gültiger LDAP-Filter | den Filter berichtigen |
| `its name is already used by …` | `WARNING` | Zwei Services haben denselben `osgi.jakartars.name`. Der mit dem höheren Ranking gewinnt | einen Namen ändern |
| `it is not registered under a type of an extension, for example ContainerRequestFilter` | `WARNING` | Der Service hat `osgi.jakartars.extension=true`, ist aber unter keinem Typ einer Extension registriert | den Typ in `service = …` der Komponente nennen |
| `the name … is not allowed, only generated names start with a dot` | `WARNING` | Ein eigener `osgi.jakartars.name` beginnt mit einem Punkt | den Namen ändern. Erlaubt ist nur `.default` für eine Anwendung |
| `the path … is already used by …` | `INFO` | Zwei Anwendungen haben denselben Pfad, die andere gewinnt | `osgi.jakartars.application.base` ändern |
| `there is no application for …` | `INFO` | Der Filter in `osgi.jakartars.application.select` passt auf keine Anwendung | beim Start oft nur vorübergehend. Sonst Filter oder Namen der Anwendung prüfen |
| `the … has no extension for …` | `INFO` | Eine mit `osgi.jakartars.extension.select` verlangte Extension fehlt. Der Service läuft nicht ohne sie | das Bundle der Extension installieren oder den Filter prüfen |
| `the application for … is not available itself` | `INFO` | Die gewählte Anwendung ist selbst fehlerhaft | deren Meldung beheben |

Für Clients lauten die Meldungen `The … is not available: …` und `The problem with the … is solved`, siehe [Clients](./osgi-client#fehler-finden).

### Einzelne Requests

| Meldung | Level | Bedeutung | Was tun |
|---|---|---|---|
| `Unexpected error <ID> in <Methode>` | `ERROR` | Eine Resource oder ein Provider hat eine Exception geworfen, die niemand abbildet. Der Client bekommt 500 mit derselben ID im Header `X-Error-Id` | mit der ID aus der Antwort die Stelle im Log suchen, dort steht der Stacktrace |
| `Unexpected error <ID>: the exception mapper … failed` | `ERROR` | Ein `ExceptionMapper` ist selbst gescheitert | den Mapper berichtigen |
| `A request failed with status <Status>` | `WARNING` | Eine Exception mit Ursache wurde auf einen Status ab 500 abgebildet | die angehängte Ursache prüfen |
| `The application at "<Pfad>" processes <N> requests at the same time, which is its limit sjrws.application.max.requests. …` | `WARNING`, nur einmal | Die [Grenze der Anwendung](./configuration#grenze-je-anwendung) ist erreicht, weitere Requests an sie bekommen 503 |
| `There are <N> suspended requests and event streams, which is the limit sjrws.max.suspended. …` | `WARNING`, nur einmal | Die Grenze für wartende Requests und Event-Streams ist erreicht, weitere bekommen 503 | siehe [503](#_503-woher-er-kommt) |
| `A request to <Methode> got no response within <N> seconds and is answered with the status 503. …` | `WARNING` | Eine `AsyncResponse` wurde nicht fortgesetzt oder eine `CompletionStage` nicht abgeschlossen | die Methode berichtigen, mit `AsyncResponse.setTimeout` ein eigenes Zeitlimit setzen oder `sjrws.suspend.timeout` ändern |
| `The method … failed after its response was sent. The client does not learn about it. …` | `WARNING` | Fehler nach dem Senden der Antwort | die Ursache in der Methode beheben |
| `The event stream of … was aborted because an event or the response headers could not be written. …` | `WARNING` | Ein Event ließ sich nicht schreiben, zum Beispiel weil ein `MessageBodyWriter` fehlt | die angehängte Ursache beheben. Ein Client, der die Verbindung beendet, steht nur unter `DEBUG` |
| `A completion callback failed. …` und `A connection callback failed. …` | `WARNING` | Ein Callback der Anwendung hat eine Exception geworfen. Der Request wird trotzdem beendet | den Callback berichtigen |
| `A request failed outside of the application and its connection is terminated. …` | `ERROR` | ein Fehler in SJRWS oder in einem Transport | mit der angehängten Ursache melden |

Query, Header, Bodies und Client-Adressen stehen nie im Log, siehe [Sicherheit](./security).

## 503: woher er kommt {#_503-woher-er-kommt}

| Ursache | Erkennbar an | Was tun |
|---|---|---|
| `sjrws.max.requests` gleichzeitige Requests sind in Arbeit, und nach einer Sekunde Warten wurde keiner fertig | `Retry-After: 1`, keine Zeile im Log | prüfen, warum Requests lange dauern. Wenn Prozessor und Speicher frei sind, `sjrws.max.requests` erhöhen |
| Eine Anwendung bearbeitet `sjrws.application.max.requests` Requests gleichzeitig | `Retry-After: 1` sofort, einmal `WARNING` im Log mit dem Pfad der Anwendung. Andere Anwendungen antworten | prüfen, warum die Requests dieser Anwendung lange dauern, oder ihre [Grenze](./configuration#grenze-je-anwendung) erhöhen |
| `sjrws.max.suspended` wartende Requests und Event-Streams sind offen | `Retry-After: 1`, einmal `WARNING` im Log | Clients schließen ihre Event-Streams nicht, oder es sind wirklich so viele. Dann `sjrws.max.suspended` und `sjrws.max.connections` erhöhen |
| Ein wartender Request bekam `sjrws.suspend.timeout` Sekunden lang keine Antwort | kein `Retry-After`, `WARNING` mit der Methode | die Methode berichtigen oder das Zeitlimit ändern |
| Der Server stoppt oder startet nach einer geänderten Konfiguration neu | `Retry-After: 1` und `Connection: close` für neue Requests. Wartende Requests bekommen 503 sofort | nichts, der Client versucht es erneut. Laufende Requests bekommen `sjrws.shutdown.timeout` Sekunden |
| Der Service einer wartenden Resource wurde abgemeldet | 503 ohne `Retry-After` | nichts, siehe [Dynamik](./dynamics) |
| Die Anwendung ruft `AsyncResponse.cancel()` auf oder liefert selbst 503 | je nach Anwendung | in der Anwendung suchen |

Die Zusammenhänge der Grenzen erklärt [Wartende Requests und Event-Streams](./configuration#wartende-requests-und-event-streams).

## Fehlersuche

| Symptom | Ursache | Abhilfe |
|---|---|---|
| Kein Port offen, kein `JakartarsServiceRuntime` | Die Konfiguration `org.gecko.sjrws.whiteboard` fehlt, es ist kein Transport installiert, oder die erste Konfiguration ist ungültig | Konfiguration anlegen, sie darf leer sein. `scr:info org.gecko.sjrws.whiteboard.Whiteboard` zeigt, was fehlt. Einen ungültigen Wert nennt das Log von Declarative Services |
| Kein Port offen, `ERROR` `The server cannot be started at …` | Port belegt oder Adresse unbekannt | anderes Programm beenden, `sjrws.port` oder `sjrws.host` ändern |
| Verbindung abgelehnt von einem anderen Rechner oder von außerhalb des Containers, lokal geht es | Der Server lauscht auf `localhost` | `sjrws.host=0.0.0.0`. Im Log steht beim Start `It can only be reached from this computer or container` |
| 404 für jede Adresse | Der Pfad stimmt nicht: `sjrws.context.path` ist ohne Angabe leer, beim Jersey-Whiteboard war es `/rest`. Im Servlet Whiteboard kommt der Pfad des Containers davor | die Adresse aus `osgi.jakartars.endpoint` nehmen und `osgi.jakartars.application.base` und `@Path` anhängen. Beim [Umstieg](./migration) `sjrws.context.path=rest` setzen |
| 404 für eine Anwendung, andere laufen | Die Anwendung ist gesperrt oder fehlerhaft, oder ihre Resource steht in `failedResourceDTOs` | `ERROR` und `WARNING` im Log und das DTO lesen, siehe [Gesperrte Anwendungen](./troubleshooting#gesperrte-anwendungen) |
| 404 direkt nach dem Start, kurz darauf geht es | Der `JakartarsServiceRuntime` ist registriert, bevor die Anwendungen erreichbar sind | auf `service.changecount` oder das DTO warten, nicht nur auf den Service |
| 421 | Der Name im `Host`-Header ist nicht erlaubt. Typisch: Zugriff über einen Reverse Proxy oder einen eigenen Namen auf einen Server, der auf Loopback lauscht | den Namen in `sjrws.allowed.hosts` eintragen |
| 400 mit `Connection: close` | Der Request ist mehrdeutig oder ungültig: kein, mehrere oder ungültige `Host`-Header (auch bei HTTP/1.0), `Content-Length` zusammen mit `Transfer-Encoding`, eine andere Übertragungskodierung als `chunked` (501 beim Server des JDK), mehrere `Content-Length`, ein Pfad, der sich nicht eindeutig normalisieren lässt, mehr als 32 Medientypen in `Accept` | den Client oder Proxy berichtigen. Unterschiede der Webserver stehen unter [Eigene Transporte](./transport#unterschiede-der-mitgelieferten-transporte) |
| 413 | Der Body ist größer als `sjrws.max.entity.size` | die Grenze erhöhen und die Folgen für den Speicher beachten, oder kleinere Requests senden. Der Server des JDK antwortet erst, wenn der Client fertig gesendet hat, siehe [Konfiguration](./configuration) |
| 431 oder geschlossene Verbindung ohne Antwort | Die Header sind größer als `sjrws.max.header.size`. Der Server des JDK schließt die Verbindung, Jetty und Netty antworten mit 431 | die Grenze erhöhen oder Cookies und Tokens verkleinern |
| 500 mit Header `X-Error-Id` | unerwartete Exception in der Anwendung | die ID im Log suchen |
| 500 bei einem Parameter | Für den Typ eines Parameters gibt es keine Umwandlung aus einem String. Beim Einrichten stand eine `WARNING` im Log | einen `ParamConverterProvider` registrieren oder den Typ ändern, siehe [Fehler finden](./troubleshooting) |
| 503 | siehe [oben](#_503-woher-er-kommt) | |
| Verbindung endet nach 30 Sekunden mitten im Upload oder Download | `sjrws.request.timeout` | erhöhen |
| Geänderte Grenzen wirken mit `server.jdk` nicht | Der Server des JDK liest sie einmal je Prozess | System Properties beim Start setzen, siehe [Einstellungen des JDK-Servers](./configuration#einstellungen-des-jdk-servers) |
| TLS: Server startet nicht | Store, Passwort oder `client.auth` ohne `truststore` | Die Meldung nennt die Eigenschaft, siehe [TLS](./configuration#tls) |
| Servlet-Filter für die Anmeldung wirkt nicht | Er gilt nur im Standardkontext, jede Anwendung hat einen eigenen | siehe [Sessions](./osgi#sessions) |
| Bundles lassen sich nicht auflösen | `org.osgi.service.jakartars` 2.0.0 ist installiert, oder ein Bundle importiert `jakarta.ws.rs` nur bis unter 4 | das API-Bundle entfernen, eigene Bundles neu bauen, siehe [Umstieg](./migration) |
| `@Reference Client` wird nicht erfüllt | kein Client-Transport installiert, der eingestellte fehlt, oder eine Extension aus `extension.filters` fehlt | `failedClientDTOs` des `JakartarsClientRuntime` und das Log lesen |

### Meldungen des Clients {#meldungen-des-clients}

Scheitert ein Aufruf, wirft der Client eine `ProcessingException`. Ihre Meldung ist bei jedem Transport dieselbe, die Exception des HTTP-Clients ist die Ursache (`getCause()`).

| Meldung beginnt mit | Request beim Server angekommen? | Was tun |
|---|---|---|
| `The host name of … cannot be resolved, so nothing was sent.` | nein | Namen und Namensauflösung des Rechners prüfen |
| `Cannot connect to …, so nothing was sent: nobody listens there or the host is not reachable.` | nein | Adresse, Server und Netz prüfen. Lauscht der Server nur auf `localhost`? |
| `No connection to … within … ms, so nothing was sent.` | nein | Adresse und Netz prüfen oder `sjrws.client.connect.timeout` erhöhen |
| `No secure connection to …, so nothing was sent: the certificate is not trusted or not for this host name, or client and server have no TLS version or cipher in common.` | nein | `sjrws.client.tls.truststore` prüfen. Der Name in der Adresse muss im Zertifikat stehen. Verlangt der Server ein Client-Zertifikat, `sjrws.client.tls.keystore` setzen |
| `No response from … within … ms. The server may still process the request.` | möglich | den Server prüfen oder `sjrws.client.read.timeout` erhöhen. Nicht blind wiederholen, wenn der Request etwas ändert |
| `The connection to … was closed before the response was complete. The server may have processed the request.` | möglich | Server und Proxies prüfen, zum Beispiel deren Zeitlimits |
| `The server sent nothing for … ms while the response was read, so the response is incomplete.` | ja | Server prüfen oder `sjrws.client.read.timeout` erhöhen |
| `The server delivered less than … bytes per second while the response was read, so the response is incomplete.` | ja | Der Body kommt zu langsam. Server und Leitung prüfen. Ist der Stream absichtlich langsam, `sjrws.client.min.data.rate` senken oder auf `0` setzen |
| `The response was not complete … ms after the request was sent, the rest is not read.` | ja | `sjrws.client.total.timeout` erhöhen oder nicht setzen |
| `The entity of the response is larger than … bytes, the most that is collected in memory.` | ja | die Antwort als `InputStream` lesen oder `sjrws.client.max.entity.size` erhöhen |
| `The response has several Content-Length headers which differ, …` | ja | Server und Proxies prüfen |
| `The client was closed while the request to … was running, so there is no response.` | möglich | den Client erst schließen, wenn alle Aufrufe fertig sind |
| `The request to … failed without a response (…).` | möglich | die Ursache der Exception lesen |

Eine `IllegalStateException` kommt nicht vom Netz, sondern vom Zustand des Clients:

| Meldung beginnt mit | Bedeutung | Was tun |
|---|---|---|
| `The client cannot be used: the client transport "…" is not available.` | Der Transport aus `sjrws.client.transport` fehlt. Die Meldung nennt die vorhandenen | den Transport installieren oder die Einstellung ändern |
| `The client cannot be used: there is no client transport.` | kein Transport installiert | zum Beispiel `org.gecko.sjrws.client.jdk` installieren |
| `The client transport "…" cannot be started, a library is missing: …` | Dem Transport fehlt eine Bibliothek | die genannte Klasse bereitstellen, siehe [Transporte](./configuration#transporte) |
| `The client was replaced, because its configuration changed or it was removed. Nothing was sent.` | In OSGi wurde der Client neu konfiguriert oder entfernt | den Service neu holen, am einfachsten mit einer dynamischen oder neu aktivierten Referenz |
| `The client is not available, it was removed or a required extension is missing` | Eine Extension aus `extension.filters` fehlt | siehe [Was bei Änderungen passiert](./osgi-client#was-bei-anderungen-passiert) |
| `The client is closed` | `close()` wurde schon aufgerufen | einen neuen Client bauen |

## Checkliste für die Produktion

Jeder Punkt nennt die Einstellung. Den Grund und die Folgen erklärt [Konfiguration](./configuration).

**Erreichbarkeit**

- [ ] `sjrws.host` bewusst gesetzt: `0.0.0.0` oder eine feste Adresse für Zugriffe aus dem Netz, `localhost` hinter einem Reverse Proxy auf demselben Rechner.
- [ ] `sjrws.port` fest gewählt, nicht `0`.
- [ ] `sjrws.allowed.hosts` enthält die Namen, unter denen Clients und Proxy den Server ansprechen. Kein `*`, wenn Browser zugreifen.
- [ ] Hinter einem Reverse Proxy: `X-Forwarded-*` wird ignoriert. Client-Zertifikate aus Headern des Proxys wertet SJRWS nicht aus.

**TLS**

- [ ] Lauscht der Server nicht nur auf Loopback, ist `sjrws.tls.keystore` gesetzt oder ein Proxy übernimmt TLS.
- [ ] Passwörter stehen in `keystore.password.file` und `truststore.password.file`, die Dateien sind nur für den Benutzer des Prozesses lesbar.
- [ ] Mit Client-Zertifikaten: `sjrws.tls.client.auth=mandatory`, und `sjrws.tls.truststore` enthält nur die eigene Zertifizierungsstelle oder die erlaubten Zertifikate.
- [ ] Clients mit eigener Zertifizierungsstelle haben `sjrws.client.tls.truststore`.

**Grenzen**

- [ ] `sjrws.max.entity.size`, `sjrws.max.requests` und der Heap passen zusammen: Im ungünstigsten Fall liegt ihr Produkt im Speicher.
- [ ] `sjrws.max.connections` ist mindestens `sjrws.max.requests` + `sjrws.max.suspended`.
- [ ] Mit Event-Streams oder Long Polling: `sjrws.max.suspended` deckt die erwarteten Clients.
- [ ] Mit `server.jdk`: nur ein Server je Prozess, oder die System Properties sind beim Start gesetzt.
- [ ] Auf kleinen Geräten: Einstellungen der JVM und kleinere Grenzen aus [Ressourcenverbrauch](./resources#einstellungen-fur-kleine-gerate), vor allem `-XX:+ExitOnOutOfMemoryError`.
- [ ] Clients: `sjrws.client.read.timeout` und `sjrws.client.max.entity.size` passen zu den Antworten, jede `Response` steht in einem `try`-with-resources.

**Header und Anwendung**

- [ ] `sjrws.security.headers` ist `true`, oder ein Proxy setzt alle Header.
- [ ] Jede Anwendung verlangt ihren Filter für die Anmeldung mit `osgi.jakartars.extension.select`. Fehlt er, ist sie nicht erreichbar statt offen.
- [ ] Was ein Client für die Sicherheit braucht, steht in `extension.filters`.
- [ ] Was die Anwendung selbst tun muss, steht unter [Sicherheit](./security#was-die-anwendung-selbst-tun-muss).

**Überwachung**

- [ ] `ERROR` und `WARNING` der Logger `org.gecko.sjrws` werden gesammelt.
- [ ] Die `failed…`-Felder im DTO des `JakartarsServiceRuntime` und des `JakartarsClientRuntime` werden geprüft, zum Beispiel bei jeder Änderung von `service.changecount`.
- [ ] Nur ein `ServerTransport` ist installiert, und `org.osgi.service.jakartars` ist nicht installiert.
