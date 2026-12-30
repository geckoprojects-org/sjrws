# Vergleich mit Jersey

Diese Seite zeigt, wie Jersey und SJRWS dieselben Aufgaben lösen: Aufbau, Weg eines Requests, Weg eines Client-Aufrufs, Injection, Lebenszyklen und OSGi. Sie beschreibt die Architektur, nicht die Qualität. Jersey ist seit langem die Referenzimplementierung und kann deutlich mehr.

Grundlage sind die Quellen von Jersey 3.1, 4.x und 5.0, von HK2 und vom OSGi-Whiteboard auf Jersey (`org.eclipse.osgitech.rest`). In den hier genannten Klassen unterscheiden sich die drei Versionen im Aufbau nicht. Gemessene Werte stehen unter [Ressourcenverbrauch](./resources), Hilfe beim Wechsel unter [Umstieg von Jersey](./migration).

## Auf einen Blick

| Thema | Jersey mit HK2 | SJRWS |
|---|---|---|
| Injection | DI-Container (HK2) hinter dem `InjectionManager` | `Injector` mit einem Plan je Klasse |
| Weg eines Requests | Kette von Stufen (`Stage`) im `ServerRuntime` | gerader Code in `ApplicationHandler.process` |
| Zustand des Requests | `RequestScope` mit einem `ThreadLocal` | `ScopedValue` |
| Änderung der Anwendung | `reload`: alte beenden, neue bauen | neue bauen, austauschen, alte zu Ende arbeiten lassen |
| Anbindung des Servers | `Container`, `ContainerProvider`, `ContainerResponseWriter` | `ServerTransport`, `Exchange` |
| Anbindung des HTTP-Clients | `Connector`, `ConnectorProvider` | `ClientTransport`, `Connector` |
| Threads für Requests | die des Webservers | ein virtueller Thread je Request |
| OSGi | eigene Schicht um Jersey und HK2 | `whiteboard` auf demselben Kern |
| Java | 11, 17 oder 21, je nach Version | 25 |

## Aufbau

```mermaid
flowchart TB
    subgraph j["Whiteboard auf Jersey"]
        direction TB
        jw["org.eclipse.osgitech.rest"] --> jc["jersey-container-servlet"] --> js["jersey-server"] --> jco["jersey-common"]
        jcl["jersey-client"] --> jco
        js --> jh["jersey-hk2"]
        jh --> hk["hk2-locator, hk2-api, hk2-utils,<br/>javassist, aopalliance"]
    end
    subgraph s["SJRWS"]
        direction TB
        sw["whiteboard"] --> ss["server"] --> sc["common"]
        st["server.jdk, .jetty,<br/>.netty oder .servlet"] --> ss
        scl["client"] --> sc
    end
```

In Jersey steht der Container für Dependency Injection im Mittelpunkt: Filter, Reader und Writer, Executoren und Resources werden beim `InjectionManager` angemeldet und von dort geholt. Beim Start einer Anwendung füllen ihn mehr als 20 `BootstrapConfigurator` nacheinander (`ApplicationHandler.initialize`). Für Objekte im Request-Scope erzeugt HK2 zur Laufzeit Proxys mit Javassist.

SJRWS hat keinen Container. Was zusammengehört, kennt sich über Konstruktoren, und was die Anwendung beisteuert, steht in der `ProviderRegistry`.

## Der Weg eines Requests

```mermaid
flowchart TB
    subgraph j["Jersey"]
        direction TB
        j1["ServletContainer / Container<br/>erzeugt ContainerRequest"] --> j2["ApplicationHandler.handle"]
        j2 --> j3["ServerRuntime.process<br/>öffnet den RequestScope"]
        j3 --> j4["Stage: ReferencesInitializer"]
        j4 --> j5["Stage: ContainerFilteringStage<br/>Filter vor der Zuordnung"]
        j5 --> j6["Stage: RoutingStage<br/>findet den Endpoint"]
        j6 --> j7["Stage: ContainerFilteringStage<br/>globale Request-Filter"]
        j7 --> j8["ResourceMethodInvoker<br/>eigene Filter, Methode"]
        j8 --> j9["Responder<br/>Stufen der Antwort, Entity"]
        j9 --> j10["ContainerResponseWriter"]
    end
    subgraph s["SJRWS"]
        direction TB
        s1["Transport<br/>erzeugt Exchange"] --> s2["RequestLimiter, Router"]
        s2 --> s3["ApplicationHandler.handle<br/>bindet den ScopedValue"]
        s3 --> s4["process: Filter vor der Zuordnung"]
        s4 --> s5["process: RequestMatcher"]
        s5 --> s6["process: Filter der Methode"]
        s6 --> s7["process: Instanz, Parameter, Methode"]
        s7 --> s8["respond: Filter, Entity"]
        s8 --> s9["Exchange.commit"]
    end
```

Die Schritte sind dieselben, denn der Standard schreibt sie vor. Der Unterschied liegt darin, wie sie verbunden sind:

- **Jersey** baut beim Start eine Kette von `Stage`-Objekten. `Stages.process` reicht einen `RequestProcessingContext` von einem zum nächsten, und am Ende liefert die Kette einen `Endpoint`, der ausgeführt wird. Weitere Schritte lassen sich einhängen, zum Beispiel für die Überwachung (`RequestEventListener`). In einem Stacktrace sieht man das Getriebe.
- **SJRWS** ruft die Schritte in einer Methode nacheinander auf. Außer Filtern und Interceptoren lässt sich nichts einhängen. In einem Stacktrace sieht man den Weg.

Eine Grenze für gleichzeitige Requests ist bei Jersey Sache des Webservers. In SJRWS setzt sie der `RequestLimiter` vor dem Kern, für jeden Transport gleich.

### Asynchrone Requests

In beiden gibt eine Methode mit `@Suspended` ihren Thread zurück. In Jersey verwaltet der `AsyncResponder` im `ServerRuntime` den wartenden Request, und ein Zeitlimit ist eine Aufgabe im `jersey-background-task-scheduler` (`JerseyRequestTimeoutHandler`). Für `@ManagedAsync` gibt es einen eigenen Pool (`jersey-server-managed-async-executor`). SJRWS hat `AsyncResponseImpl` und einen gemeinsamen Timer (`SuspendTimer`). Etwas wie `@ManagedAsync` braucht es nicht, denn jede Methode läuft ohnehin in einem eigenen Thread.

## Der Weg eines Client-Aufrufs

| Schritt | Jersey | SJRWS |
|---|---|---|
| Objekte der API | `JerseyClient`, `JerseyWebTarget`, `JerseyInvocation` | `ClientImpl`, `TargetImpl`, `InvocationImpl` |
| Vorbereiteter Zustand | `ClientRuntime` mit eigenem `InjectionManager` | `ClientRuntime` mit einer `ProviderRegistry` |
| Filter | Stufen in `ClientRuntime.invoke`, innerhalb des `RequestScope` | nacheinander aufgerufen in `InvocationImpl` |
| HTTP | `Connector.apply`, normalerweise `HttpUrlConnector` auf `HttpURLConnection` | `Connector.send`, normalerweise auf `java.net.http.HttpClient` |
| Asynchrone Aufrufe | Pool `jersey-client-async-executor`, normalerweise ohne Grenze | ein virtueller Thread je Aufruf |
| Grenzen für die Antwort | Zeitlimits des Connectors | dazu Größe, Mindestdatenrate und Gesamtzeit |

In beiden kann man für asynchrone Aufrufe mit `ClientBuilder.executorService(...)` einen `ExecutorService` mitgeben.

## Injection

```mermaid
flowchart TB
    subgraph j["Jersey"]
        direction TB
        a1["Binder: welcher Typ,<br/>welcher Scope"] --> a2["InjectionManager<br/>(ServiceLocator von HK2)"]
        a2 --> a3["sucht den Service,<br/>erzeugt ihn mit seinen Abhängigkeiten"]
        a3 --> a4["Proxy für Objekte im Request-Scope,<br/>RequestScope findet das aktuelle"]
    end
    subgraph s["SJRWS"]
        direction TB
        b1["Injector.Plan<br/>einmal je Klasse"] --> b2["Felder und Setter füllen"]
        b2 --> b3["kleiner Proxy für Interfaces,<br/>ContextLookup.CURRENT findet den Request"]
    end
```

- **HK2** ist ein allgemeiner Container: eigene Binder, Scopes, Qualifier, Factories und Interceptoren. Dafür verwaltet es jeden Baustein, und eine Proxy-Klasse zur Laufzeit zu erzeugen kostet Zeit und Speicher.
- **SJRWS** kennt nur, was der Standard braucht: `@Context`, die Annotationen für Parameter und `@Inject` über ein einziges Interface (`InjectionProvider`). Es gibt keinen `AbstractBinder` und kein `@RequestScoped`.
- Der Zustand eines Requests steht in Jersey in einem `ThreadLocal`, der für jeden Thread gesetzt und wieder entfernt werden muss (`RequestScope.runInScope`). In SJRWS ist ein `ScopedValue` für die Dauer eines Aufrufs gebunden und kann nicht vergessen werden.

## Lebenszyklen

Was geschieht, wenn eine Resource hinzukommt, während Requests laufen?

```mermaid
sequenceDiagram
    participant C as Änderung
    participant J as Jersey (reload)
    participant S as SJRWS
    C->>J: neue Konfiguration
    Note over J: alte Anwendung beenden
    Note over J: neue Anwendung bauen
    Note over J: die neue bearbeitet Requests
    C->>S: neuer Stand der Services
    Note over S: neuen ApplicationHandler bauen
    Note over S: im Router austauschen
    Note over S: der alte beendet seine Requests, danach werden seine Services zurückgegeben
```

- **Jersey** beendet in `ServletContainer.reload` die alte Anwendung, bevor es die neue baut. Das Whiteboard auf Jersey schützt das mit einer Sperre im `WhiteboardServletContainer`: Ein Reload wartet auf die laufenden Requests, und neue Requests warten auf den Reload. Schlägt das Bauen fehl, muss die Anwendung neu aufgesetzt werden.
- **SJRWS** baut den neuen Handler neben dem alten. Requests warten nicht auf eine Änderung. Schlägt das Bauen fehl, findet das Whiteboard den Service, der die Ursache ist, meldet ihn, und die Anwendung läuft ohne ihn (siehe [Fehler finden](./troubleshooting)).

## OSGi

| Thema | Whiteboard auf Jersey | SJRWS |
|---|---|---|
| Aus Services werden Anwendungen | `JerseyServiceRuntime` mit `JerseyApplicationProvider`, `JerseyResourceProvider`, `JerseyExtensionProvider` | `Selection` rechnet nur mit den Properties, `Deployment` holt die Services |
| Resource als Service | `PrototypeServiceBinder` meldet je Klasse eine `InjectableFactory` bei HK2 an | `Instances` holt die Instanz und gibt sie nach dem Request zurück |
| Je Anwendung | ein `ApplicationHandler` von Jersey mit einem `InjectionManager` | ein `ApplicationHandler` von SJRWS |
| Server | Servlet Whiteboard oder ein eigener Jetty | Servlet Whiteboard, JDK, Jetty oder Netty |
| Konfigurierte Clients | nein | [Clients aus Konfigurationen](./osgi-client) mit Erweiterungen als Services |

Jersey und HK2 kommen aus einer Welt mit einem gemeinsamen Klassenpfad. Das Whiteboard muss deshalb ihre Bundles starten und den Classloader des Threads setzen. SJRWS besteht aus Bundles, die das nicht brauchen, und ohne OSGi laufen dieselben Klassen auf dem Klassenpfad.

## Was daraus folgt

- **Weniger Code und weniger Abhängigkeiten.** Der Kern (`common`, `server`, `client`, `whiteboard`) hat rund 21.500 Zeilen einschließlich Kommentaren und braucht außer der Jakarta-API nichts. In Jersey haben `core-common`, `core-server` und `core-client` rund 160.000 Zeilen, HK2 nicht mitgezählt.
- **Java 25 ist Pflicht.** Virtuelle Threads und `ScopedValue` tragen den Aufbau.
- **Blockierender Code ist der Normalfall.** Eine Resource-Methode darf blockieren und belegt dabei nur einen virtuellen Thread. Mehr dazu unter [Threads und Grenzen](./threads).
- **Was Jersey über HK2 anbietet, gibt es nicht:** eigene Binder und Scopes, `ResourceConfig`, Ereignisse zur Überwachung, Modell-Prozessoren und die Module von Jersey. Wer sie braucht, bleibt bei Jersey.
