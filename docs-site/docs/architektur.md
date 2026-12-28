# Architektur

Diese Seite erklärt, wie SJRWS innen aufgebaut ist: welche Klasse was tut, warum es sie gibt und wie sie zusammenhängen. Sie ist für Leute gedacht, die den Code beurteilen oder ändern wollen, ohne ihn erst ganz zu lesen. Wer SJRWS nur benutzt, braucht sie nicht.

Alle Klassen liegen unter `org.eclipse.osgitech.sjrws`. Genannt wird immer `Modul: Klasse`, das Modul ist zugleich das Bundle.

## Die Leitgedanken

Fast jede Entscheidung im Code folgt aus einem dieser fünf Sätze. Wer sie kennt, kann die meisten Klassen vorhersagen.

1. **Ein Request läuft in einem virtuellen Thread von Anfang bis Ende.** Es gibt keine Pipeline aus Stufen und keine Callbacks im Kern. Der Code ist deshalb gewöhnlicher, blockierender Java-Code, und ein Stacktrace zeigt den ganzen Weg.
2. **Das Modell einer Anwendung ändert sich nie.** Kommt oder geht eine Resource, entsteht ein neues Modell, und das alte arbeitet seine Requests zu Ende. Dadurch braucht der Weg eines Requests keine Sperren.
3. **Der HTTP-Server ist austauschbar.** Der Kern kennt nur eine kleine Schnittstelle (`Exchange`), hinter der JDK, Jetty, Netty oder ein Servlet-Container stehen. Dasselbe gilt im Client.
4. **Kein Container für Dependency Injection.** `@Context` und `@Inject` werden mit Reflection einmal je Klasse geplant und dann nur noch ausgeführt. Der Zustand eines Requests liegt in einem `ScopedValue`.
5. **Fehler werden erklärt, Grenzen sind voreingestellt.** Jede Grenze (Größe, Anzahl, Zeit) hat einen Wert ab Werk, und wer an sie stößt, bekommt eine Meldung, die sagt, was zu tun ist.

## Module

```
                         jakarta.ws.rs-api
                                │
                             common                 Typen der API, Provider, Injection
                    ┌───────────┴───────────┐
                 server                   client
        ┌──────────┼─────────┐      ┌───────┼────────┬─────────┐
   server.jdk  server.jetty  │  client.jdk  client.apache  client.jetty
   server.netty  server.servlet               client.netty
        └──────────┬─────────┘
               whiteboard                 nur OSGi: Services zu Anwendungen

   inject, json.nano, json.b, codec       Zusätze, jeder für sich
```

| Modul | Aufgabe | Hängt ab von |
|---|---|---|
| `common` | alles, was Server und Client teilen: `Response`, `UriBuilder`, Header, Medientypen, Provider, Injection | nur der Jakarta-API |
| `server` | Weg eines Requests, Zuordnung zur Methode, Schnittstelle zum HTTP-Server, Start ohne OSGi | `common` |
| `server.*` | je ein HTTP-Server hinter der Schnittstelle | `server` und der jeweilige Webserver |
| `client` | Client-API, Schnittstelle zum HTTP-Client, in OSGi die Clients aus Konfigurationen | `common` |
| `client.*` | je ein HTTP-Client hinter der Schnittstelle | `client` und der jeweilige HTTP-Client |
| `whiteboard` | das OSGi Jakarta REST Whiteboard: beobachtet Services und baut daraus Anwendungen | `common`, `server` |
| `inject`, `json.*`, `codec` | `@Inject` für OSGi-Services, JSON, EMF | `common` |

Die Trennung ist streng: `server` kennt keinen Webserver und kein OSGi-Whiteboard, `whiteboard` kennt keinen Webserver, ein Transport kennt keine Resources. Die Klassen in `common`, `server` und `client`, die OSGi benutzen, werden ohne Framework nie geladen. Deshalb laufen diese Module auch als gewöhnliche Jars auf dem Klassenpfad.

## common: was beide Seiten brauchen

| Klasse | Was sie tut | Warum |
|---|---|---|
| `SjrwsRuntimeDelegate` | Einstieg der Jakarta-API in die Implementierung: erzeugt `ResponseBuilder`, `UriBuilder`, Header-Umsetzer | Die API findet ihre Implementierung über genau diese eine Klasse |
| `Config` | Eigenschaften und registrierte Komponenten einer Anwendung, eines Clients oder einer einzelnen Methode | `Configurable` kommt in der API an fünf Stellen vor und soll überall gleich arbeiten |
| `ProviderRegistry` | die Provider einer `Config`, nach Typ und Priorität sortiert: Reader, Writer, ExceptionMapper, ContextResolver | Die Auswahl des passenden Providers ist im Standard genau festgelegt und wird je Request gebraucht |
| `BasicProviders`, `DataSourceProvider`, `XmlSourceProvider` | die Reader und Writer, die jede Implementierung mitbringen muss (`String`, `byte[]`, `InputStream`, `File`, Formulare und so weiter) | Pflicht laut Standard |
| `MessageBodies` | liest und schreibt eine Entity durch die Kette der Interceptors bis zum Reader oder Writer | Server und Client tun dabei dasselbe |
| `Injector` | erzeugt Instanzen und füllt ihre Felder und Setter | siehe [Injection](#injection) |
| `ContextLookup` | die Quelle der Werte für `@Context`, mit dem `ScopedValue` `CURRENT` für den laufenden Request | verbindet den `Injector` mit dem Request, ohne dass `common` den Server kennt |
| `ResponseImpl`, `ResponseBuilderImpl` | die `Response`, vom Programm gebaut oder vom Client empfangen | ein Typ für beide Richtungen |
| `Headers`, `MessageHeaders`, `HeaderDelegates`, `HeaderUtil` | Header ohne Unterschied von Groß- und Kleinschreibung, typisierter Zugriff, Umwandlung von und zu Text | Header kommen von außen und müssen streng gelesen werden |
| `MediaTypes`, `Variants` | Medientypen parsen, vergleichen, ordnen; Auswahl einer Variante | Grundlage der Zuordnung von Requests und der Wahl des Antwort-Typs |
| `UriBuilderImpl`, `UriUtil` | URIs bauen, kodieren, normalisieren | |
| `EntityPartImpl`, `MultipartFormat` | `multipart/form-data` | |
| `Usage` | zählt, wer etwas benutzt, und gibt es erst nach dem letzten frei | Grundlage dafür, dass beim Abmelden nichts unter einem laufenden Request verschwindet |
| `osgi.UpdateWorker` | führt nach Änderungen genau eine Aktualisierung aus, in einem virtuellen Thread, der nur existiert, solange es etwas zu tun gibt | Service-Ereignisse sollen nichts tun und keine Sperre halten |
| `osgi.WhiteboardService` | ein Service des Whiteboards mit Zähler für alles, was von ihm geholt wurde | sagt, wann ein abgemeldeter Service nicht mehr benutzt wird |
| `spi.*` | Erweiterungspunkte: `ContextValueProvider`, `InjectionProvider`, `ServerProvider`, `Settings`, `TlsOptions` | was andere Bundles beisteuern oder was Server und Client gleich lesen |

`spi.ServerProvider` löst eine Abhängigkeit in die falsche Richtung auf: Der `RuntimeDelegate` in `common` muss `SeBootstrap` anbieten, den Server gibt es aber erst im Modul `server`. `common` definiert deshalb nur die Schnittstelle, `server` liefert sie.

## Server

### Der Weg eines Requests

```
 Webserver (JDK, Jetty, Netty, Servlet-Container)
     │   erzeugt je Request ein Exchange, ruft handle() in einem virtuellen Thread
     ▼
 RequestLimiter          höchstens sjrws.max.requests gleichzeitig, sonst 503
     ▼
 Router                  prüft den Request, wählt die Anwendung mit dem längsten passenden Pfad
     ▼
 ApplicationHandler      eine je Anwendung
     │  1. ServerRequest anlegen, als ScopedValue binden
     │  2. Filter vor der Zuordnung (@PreMatching)
     │  3. RequestMatcher: Resource-Klasse und Methode finden
     │  4. Filter der Methode
     │  5. Instanz holen (InstanceProvider), Parameter erzeugen (Parameters)
     │  6. Methode aufrufen
     │  7. Ergebnis oder Exception in eine Response umsetzen (ExceptionMapper)
     │  8. Response-Filter, dann Entity schreiben (MessageBodies → CommitStream)
     ▼
 Exchange.commit()       Status und Header gehen an den Webserver, der Body folgt
```

Die Schritte 2 bis 8 stehen in `ApplicationHandler.process` und `respond` untereinander. Wer den Weg verstehen will, liest diese beiden Methoden.

### Die Klassen

| Klasse | Was sie tut | Warum |
|---|---|---|
| `transport.Exchange` | ein HTTP-Request mit seiner Antwort, vom Transport implementiert: Methode, Pfad, Header, Body lesen, `commit`, `abort`, `suspend` | die einzige Stelle, an der der Kern den Webserver sieht |
| `transport.ServerTransport` | startet und stoppt einen Webserver mit `ServerOptions` | in OSGi ein Service, sonst über den `ServiceLoader` gefunden |
| `transport.ServerOptions` | die Einstellungen eines Servers: Adresse, Grenzen, Zeitlimits, TLS | jeder Transport bekommt dieselben Werte und setzt sie mit seinen Mitteln um |
| `transport.RequestLimiter` | begrenzt die gleichzeitig bearbeiteten Requests; weitere warten kurz und bekommen dann 503 | eine schnelle Absage ist besser als ein voller Heap. Für Webserver, die das nicht selbst können |
| `transport.Watchdog` | beendet, was ein Client zu lange verzögert; ein virtueller Thread für alles | für Webserver ohne eigenes Zeitlimit dafür |
| `transport.Lingering` | liest und verwirft den Rest eines Requests, dessen Antwort die Verbindung schließt | sonst verliert der Client die Antwort durch einen Reset |
| `Router` | Einstieg für alle Transporte: prüft den Request (Größe der Header, Pfad), wählt die Anwendung, zählt die wartenden Requests | hält die Liste der Anwendungen, die das Whiteboard als Ganzes austauscht |
| `ApplicationHandler` | bearbeitet die Requests einer Anwendung, siehe oben | das unveränderliche Modell einer Anwendung mit allem, was vorab berechnet werden kann |
| `ResourceClass`, `ResourceMethod` | das Modell einer Resource-Klasse und ihrer Methoden: Pfad, HTTP-Methode, `@Consumes`, `@Produces`, Art (`SYNCHRONOUS`, `SUSPENDED`, `EVENT_STREAM`), Kette der Filter und Interceptors | Annotationen werden einmal gelesen, nicht je Request |
| `PathPattern` | ein Pfad-Template als regulärer Ausdruck | Abschnitt 3.7.3 des Standards |
| `RequestMatcher` | findet zu einem Request die Methode und bestimmt den Medientyp der Antwort | Abschnitt 3.7.2 des Standards, die aufwendigste Regel der Spezifikation |
| `ServerRequest` | alles, was zu einem Request gehört: `ContainerRequestContext`, `Request`, `HttpHeaders`, `SecurityContext`, Eigenschaften, was am Ende freizugeben ist | ein Objekt je Request statt vieler; es ist zugleich die Quelle für `@Context` |
| `UriInfoImpl` | die URI des Requests und der Stand der Zuordnung | |
| `Parameters` | erzeugt die Werte für `@PathParam`, `@QueryParam`, `@HeaderParam` und die anderen | die Umwandlung je Parameter wird einmal geplant |
| `FormData` | das Formular im Body, URL-kodiert oder multipart | |
| `InstanceProvider` | liefert die Instanz einer Resource-Klasse für einen Request | ohne OSGi erzeugt sie der `Injector`, im Whiteboard kommt sie aus einem Service |
| `ServerResponse` | die Antwort, wie die Response-Filter sie sehen | |
| `CommitStream` | sendet die Header so spät wie möglich | eine kleine Entity bekommt so ein `Content-Length`, und ein Fehler beim Schreiben kann noch sauber beantwortet werden |
| `UnreadBody` | behandelt den Body eines Requests, den niemand zu Ende gelesen hat | |
| `SecurityHeaders` | die von OWASP empfohlenen Header der Antwort | Sicherheit ab Werk |
| `AsyncResponseImpl`, `SuspendTimer`, `AsyncReturnAdapter` | wartende Requests: Zustand, gemeinsames Zeitlimit, Rückgabetypen wie `CompletionStage` | siehe [Threads](#threads) |
| `EventSink`, `Broadcaster`, `OutboundEvent` | Server-Sent Events | |
| `Bootstrap`, `BootstrapComponent` | Start ohne OSGi über `SeBootstrap`, und dasselbe innerhalb von OSGi | |

### Warum das Modell unveränderlich ist

`ApplicationHandler` berechnet beim Erzeugen alles, was nicht vom einzelnen Request abhängt: die Muster der Pfade, die sortierten Provider, je Methode die Kette der Filter und Interceptors, je Klasse den Plan für die Injection. Danach ändert sich nichts mehr.

Ändert sich die Anwendung, baut das Whiteboard einen neuen Handler und tauscht im `Router` die ganze Liste aus (`setApplications`). Der alte Handler wird mit `retire` stillgelegt: Er nimmt keine neuen Requests mehr an, arbeitet die laufenden zu Ende und meldet dann, dass er leer ist. Erst danach werden seine Services zurückgegeben.

Der Preis ist, dass jede Änderung einen neuen Handler kostet. Der Gewinn ist, dass der Weg eines Requests ohne Sperre auskommt und ein Request nie einen halb geänderten Zustand sieht.

### Die Transporte

Jeder Transport besteht aus zwei Teilen: einer Klasse, die den Webserver startet und stoppt, und einem `Exchange` für dessen Request-Objekt.

| Modul | Klassen | Besonderheit |
|---|---|---|
| `server.jdk` | `JdkTransport`, `JdkExchange` | der HTTP-Server des JDK, keine weitere Abhängigkeit |
| `server.jetty` | `JettyTransport`, `JettyExchange`, `Deadline` | Jetty als eigener Server |
| `server.netty` | `NettyTransport`, `Connections`, `Connection`, `NettyExchange`, `RequestBody`, `ResponseBody` | Netty arbeitet mit Ereignissen; `Connection` übergibt jeden Request an einen virtuellen Thread, `RequestBody` und `ResponseBody` machen aus den Ereignissen blockierende Streams |
| `server.servlet` | `WhiteboardTransport`, `ServletConnector`, `RestServlet`, `ServletExchange`, `ServletTransport` | kein eigener Server: `ServletConnector` meldet Servlets am HTTP Whiteboard an, `RestServlet` reicht jeden Aufruf als `ServletExchange` weiter |

Im Servlet-Container entscheidet der Container über Adresse, Verbindungen, Zeitlimits und TLS. Was ein Transport genau leisten muss, steht unter [Eigene Transporte](./transport).

## Whiteboard

Das Whiteboard macht aus OSGi-Services Anwendungen. Es arbeitet in zwei getrennten Schritten: Ereignisse merken, und später alles in einem Zug umsetzen.

```
 Service-Ereignisse ──► Whiteboard          merkt nur, was sich geändert hat
                           │
                       UpdateWorker         ein virtueller Thread, fasst Änderungen zusammen
                           ▼
                        Selection           rechnet nur auf den Properties:
                           │                welcher Service gehört zu welcher Anwendung?
                           ▼
                        Deployment          je Anwendung: Instanzen der Extensions holen,
                           │                ApplicationHandler bauen
                           ▼
                  Router.setApplications    alle Anwendungen auf einmal austauschen
                           ▼
                          Dtos              Zustand als JakartarsServiceRuntime veröffentlichen
```

| Klasse | Was sie tut | Warum |
|---|---|---|
| `Whiteboard` | die DS-Komponente: verfolgt Anwendungen, Resources und Extensions, startet den Server, registriert den `JakartarsServiceRuntime` | existiert nur mit einer Konfiguration und einem Transport |
| `Selection` | entscheidet, welche Services zu welcher Anwendung gehören: `osgi.jakartars.application.select`, `extension.select`, Namen, Rangfolge, doppelte Pfade | arbeitet nur auf den Properties, ruft also weder das Framework noch die Services. Dadurch ist die ganze Auswahl ohne OSGi testbar |
| `Deployment` | eine Anwendung mit den Instanzen ihrer Extensions und ihrem `ApplicationHandler` | hält fest, welche Services geholt wurden, und gibt sie zurück, wenn kein Request sie mehr benutzt |
| `Instances` | der `InstanceProvider` für Resources, die Services sind | holt je Request die Instanz, bei Prototype-Scope eine eigene, und gibt sie mit dem Request frei |
| `Server` | der laufende Server mit dem Transport und den Einstellungen, mit denen er gestartet wurde | erkennt, ob eine Änderung einen Neustart des Servers braucht |
| `Dtos` | baut die DTOs für den Zustand und die Fehler | |
| `Settings` | die Konfiguration des Whiteboards | |
| `Extensions` | die Typen, die eine Extension haben kann | Abschnitt 151.5 der OSGi-Spezifikation |
| `PromiseAdapter` | lässt Methoden ein OSGi `Promise` zurückgeben | |

Zwei Regeln sind für die Lebenszyklen entscheidend:

- **Ereignisse tun keine Arbeit.** Ein Service-Ereignis trägt nur ein, was sich geändert hat, und weckt den `UpdateWorker`. Viele Änderungen kurz nacheinander ergeben eine Aktualisierung. Während sie läuft, hält das Whiteboard keine Sperre, weil dabei das Framework und fremde Bundles aufgerufen werden.
- **Abmelden wartet.** Wird ein Service abgemeldet, wartet das Ereignis, bis kein Request ihn mehr benutzt, aber nur eine begrenzte Zeit. Die Zähler dafür sind `WhiteboardService` und `Usage` aus `common`.

Was Aufrufer davon sehen, steht unter [Dynamik der Services](./dynamik).

## Injection {#injection}

Es gibt keinen DI-Container. Der `Injector` aus `common` erledigt alles in zwei Schritten.

- **Planen, einmal je Klasse:** `Injector.Plan` hält fest, welcher Konstruktor benutzt wird und welche Felder und Setter mit `@Context`, `@Inject` oder einer der `@...Param`-Annotationen zu füllen sind. Was die Klasse nicht erfüllen kann, fällt hier auf und nicht erst beim ersten Request.
- **Ausführen, je Instanz:** Der Plan wird nur noch abgearbeitet.

Für `@Context` gilt eine Besonderheit. Interfaces wie `UriInfo` oder `HttpHeaders` werden als kleiner Proxy eingesetzt, der den Wert bei jedem Aufruf über `ContextLookup.CURRENT` nachschlägt. Dieses `ScopedValue` bindet der `ApplicationHandler` für die Dauer eines Requests an den `ServerRequest`. Dadurch kann eine einzige Instanz viele Requests gleichzeitig bedienen, und ein OSGi-Service kann zu mehreren Anwendungen gehören. Was nur für einen Request erzeugt wird, bekommt den Wert direkt.

Eigene Typen für `@Context` liefert ein `ContextValueProvider`. `@Inject` für OSGi-Services liefert das Modul `inject` über die Schnittstelle `InjectionProvider`.

## Client

### Der Weg eines Aufrufs

```
 ClientBuilderImpl ─► ClientImpl ─► TargetImpl ─► InvocationBuilder ─► InvocationImpl
                          │                                                │
                     Connections                                   1. ClientRuntime: Filter und Provider
                     (Connector, Threads,                          2. Request-Filter
                      Timeouts)                                    3. Entity schreiben (EntityBuffer oder BodyPipe)
                          │                                        4. Connector.send() wartet auf die Header
                     ClientTransport                               5. Response-Filter
                     (jdk, apache, jetty, netty)                   6. Entity lesen über ResponseStream
```

| Klasse | Was sie tut | Warum |
|---|---|---|
| `ClientBuilderImpl` | erzeugt Clients, jeden mit eigenen Verbindungen | |
| `ClientImpl`, `TargetImpl`, `InvocationBuilder` | die Objekte der Client-API, jedes mit eigener `Config` | Änderungen an einem Ziel dürfen den Client nicht ändern |
| `ClientRuntime` | die erzeugten und sortierten Komponenten einer `Config` | wird einmal je Konfiguration berechnet, nicht je Aufruf |
| `InvocationImpl` | ein vorbereiteter Aufruf: führt die Schritte oben aus | die Entsprechung zu `ApplicationHandler.process` |
| `ClientRequest`, `ClientResponse` | Request und Response, wie die Client-Filter sie sehen | |
| `Connections` | die Verbindungen und Threads eines Clients; alles entsteht bei der ersten Benutzung | mehrere Clients können sie teilen, weil ein HTTP-Client eigenen Speicher und oft einen eigenen Thread braucht |
| `Transports` | findet den `ClientTransport` für einen Client | |
| `transport.ClientTransport`, `Connector` | Schnittstelle zum HTTP-Client: `send` schickt einen Request und wartet auf die Header | die einzige Stelle, an der der Kern den HTTP-Client sieht |
| `transport.ClientOptions`, `TransportRequest`, `TransportResponse` | Einstellungen und die beiden Nachrichten | |
| `EntityBuffer` | sammelt eine Entity, deren Länge vor dem Senden bekannt sein muss | |
| `BodyPipe` | reicht eine gestreamte Entity vom schreibenden Thread an den Transport, der sie sendet | hält höchstens ein paar Kilobyte, der Schreiber wartet |
| `ResponseStream` | die Entity der Antwort mit Lese- und Gesamtzeitlimit | das Zeitlimit des HTTP-Clients endet mit den Headern; eine hängende Verbindung würde den Leser sonst für immer blockieren |
| `Timeouts` | überwacht die Antworten, die noch nicht zu Ende gelesen sind; ein virtueller Thread für alle | |
| `Failures` | sagt in einem Satz, warum ein Aufruf keine Antwort bekam, für jeden Transport in denselben Worten | Fehlermeldungen haben Vorrang |
| `Invoker` | alle asynchronen Aufrufe (`async()`, `rx()`) | |
| `SseSource`, `InboundEvent` | empfängt Server-Sent Events und verbindet sich neu | |

Die Transporte (`client.jdk`, `client.apache`, `client.jetty`, `client.netty`) bestehen jeweils aus einer Klasse `…ClientTransport` und dem, was der jeweilige HTTP-Client zusätzlich braucht. Ohne Einstellung wird `jdk` benutzt.

### Clients in OSGi

Im Paket `client.osgi` entstehen Clients aus Konfigurationen, mit den Extensions, die als Services registriert sind.

| Klasse | Was sie tut |
|---|---|
| `ClientWhiteboard` | die Komponente: verfolgt Konfigurationen und Extensions, arbeitet wie das Server-Whiteboard mit einem `UpdateWorker` |
| `ClientDefinition`, `ClientConfiguration` | die Konfiguration eines Clients |
| `ClientExtensions` | entscheidet, welche Extensions zu einem Client gehören |
| `NamedClient` | registriert für einen Client einen `ClientBuilder` und einen fertigen `Client`, aber nur, solange alle verlangten Extensions da sind |
| `ClientRuntime` (in `client.osgi`), `client.runtime.*` | veröffentlicht den Zustand der Clients als Service mit DTOs |

Siehe [Clients und Client-Bindung](./osgi-client).

## Threads {#threads}

### Server

| Thread | Wer startet ihn | Wie lange |
|---|---|---|
| virtueller Thread `sjrws-…` je Request | der Transport | für die Dauer von `handle` |
| Plattform-Threads des Webservers | der Webserver | bis `stop()`, siehe die Tabelle unter [Eigene Transporte](./transport) |
| ein virtueller Thread des `Watchdog` je Server | der Transport, falls der Webserver ihn braucht | solange der Server läuft |
| ein virtueller Thread des `UpdateWorker` | das Whiteboard | nur während einer Aktualisierung |

Für Requests gibt es keinen Pool und keinen Executor zum Einstellen. Begrenzt wird die Zahl, nicht die Threads:

- `sjrws.max.requests` begrenzt, wie viele Requests gleichzeitig in `handle` sind (`RequestLimiter`).
- `sjrws.max.suspended` begrenzt Requests, die ohne Thread auf ihre Antwort warten, und Event-Streams zusammen (`Router`).
- `sjrws.application.max.requests` begrenzt zusätzlich die Requests einer einzelnen Anwendung (`ApplicationHandler`), damit eine langsame Anwendung den anderen nicht alle Plätze nimmt. Siehe [Grenze je Anwendung](./konfiguration#grenze-je-anwendung).

Ein Request mit `@Suspended AsyncResponse`, eine Methode mit `CompletionStage` als Ergebnis und ein Event-Stream geben ihren Thread zurück, sobald die Methode zurückkehrt. Die Antwort schreibt später der Thread, der `resume` aufruft oder das Ergebnis liefert. Das gemeinsame Zeitlimit dafür verwaltet `SuspendTimer` ohne eigenen Thread: Alle warten gleich lange, also läuft immer der älteste zuerst ab, und ein Timer für diesen genügt.

### Client

| Thread | Wer startet ihn | Wozu |
|---|---|---|
| der Thread des Aufrufers | die Anwendung | synchrone Aufrufe laufen dort, Filter und das Lesen der Entity eingeschlossen |
| virtuelle Threads `sjrws-client-…` | `Connections` | Entities, die als Stream gesendet werden, und was der Client sonst selbst tut |
| ein virtueller Thread von `Timeouts` | `Connections` | nur solange es Antworten zu überwachen gibt |
| Threads des HTTP-Clients | der Transport | je nach Transport, `apache` braucht keinen |

Einen `ExecutorService` kann man dem Client mit `ClientBuilder.executorService(...)` geben. Er führt nur die asynchronen Aufrufe der Anwendung aus (`async()`, `rx()`, `submit`), nicht die interne Arbeit des Clients, und darf deshalb klein sein. Beim Schließen des Clients bleibt er unberührt.

Alle Einstellungen dazu stehen unter [Konfiguration](./konfiguration).

## Vergleich mit Jersey

Der Vergleich beschreibt den Aufbau, nicht die Qualität. Jersey ist die Referenzimplementierung und kann deutlich mehr.

| Thema | Jersey mit HK2 | SJRWS |
|---|---|---|
| Injection | ein DI-Container (HK2, über `InjectionManager`) mit Scopes, Bindern und zur Laufzeit erzeugten Proxys; fast jeder Baustein ist ein Service im Container | `Injector` mit einem Plan je Klasse; Zustand des Requests im `ScopedValue` |
| Weg eines Requests | eine Kette von Stufen (`Stage`), die im `ServerRuntime` mit Callbacks und einem eigenen Request-Scope ausgeführt wird | gerader Code in einem virtuellen Thread: `ApplicationHandler.process` |
| Modell | `ResourceConfig` und ein Resource-Modell, das beim Start aufgebaut und über `reload` ersetzt werden kann | unveränderlicher `ApplicationHandler`, der bei jeder Änderung ersetzt wird |
| Anbindung des Servers | `Container` und `ContainerProvider` je Webserver | `ServerTransport` und `Exchange` |
| Anbindung des HTTP-Clients | `Connector` und `ConnectorProvider` | `ClientTransport` und `Connector` |
| Threads am Server | Threads des Webservers, dazu Executor-Provider für asynchrone Requests und Timer | ein virtueller Thread je Request, kein Pool |
| OSGi | eigene Schicht (`org.eclipse.osgitech.rest`), die Jersey und HK2 in das Whiteboard einbettet und bei Änderungen die Anwendung neu lädt | `whiteboard` baut direkt auf dem Kern auf |
| Erweiterbarkeit | sehr groß: eigene Binder, Scopes, Modell-Prozessoren, viele Module | bewusst klein: die Erweiterungspunkte des Standards, dazu `spi` und die Transporte |

Was daraus folgt:

- **Weniger Code und weniger Abhängigkeiten.** Der Kern (`common`, `server`, `client`, `whiteboard`) hat rund 21.000 Zeilen und braucht außer der Jakarta-API nichts.
- **Java 25 ist Pflicht.** Virtuelle Threads und `ScopedValue` tragen den Aufbau.
- **Was Jersey über HK2 anbietet, gibt es nicht:** `AbstractBinder`, `@RequestScoped`, `ResourceConfig`, die Jersey-eigenen Module. Die Entsprechungen stehen unter [Umstieg von Jersey](./umstieg).
- **Blockierender Code ist der Normalfall.** Eine Resource-Methode darf blockieren, sie belegt dabei nur einen virtuellen Thread. Lange Rechenarbeit auf vielen Requests gleichzeitig begrenzt `sjrws.max.requests`.

## Wo man anfängt zu lesen

| Frage | Einstieg |
|---|---|
| Wie wird ein Request bearbeitet? | `server: ApplicationHandler.handle`, `process`, `respond` |
| Wie wird die Methode gefunden? | `server: RequestMatcher.match` |
| Wie kommt ein Request vom Webserver herein? | `server: Router.handle` und das `…Exchange` des Transports |
| Wie entsteht aus Services eine Anwendung? | `whiteboard: Whiteboard` (Aktualisierung), dann `Selection` und `Deployment` |
| Wie funktioniert `@Context`? | `common: Injector`, `ContextLookup` |
| Wie läuft ein Client-Aufruf? | `client: InvocationImpl.invoke` |
| Wo sind die Grenzen und Zeitlimits? | `server: transport.ServerOptions`, `client: transport.ClientOptions` |
