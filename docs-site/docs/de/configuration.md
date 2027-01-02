# Konfiguration

Diese Seite ist die Referenz für alle Einstellungen von SJRWS: Namen, Standardwerte, Bereiche und Gründe stehen nur hier. Jede Gruppe hat eine Tabelle zum Nachschlagen und darunter eine Tabelle mit dem Grund für den Standardwert und den Folgen einer Änderung. Wie man ein System damit aufbaut, überwacht und Fehler behebt, steht unter [Betrieb](./operations). Die Benutzung von TLS in der Anwendung steht unter [TLS](./tls), das Verhalten des Whiteboards unter [Whiteboard](./osgi).

## Wo die Einstellungen stehen

| Variante | Ort der Einstellungen |
|---|---|
| Server im OSGi Whiteboard | Konfiguration mit der PID `org.gecko.sjrws.whiteboard` |
| Benannter Client in OSGi | je Client eine Konfiguration der Factory-PID `org.gecko.sjrws.client` |
| Server ohne OSGi | `SeBootstrap.Configuration`, siehe [Ohne OSGi](#ohne-osgi) |
| `RestServlet` in einem Servlet-Container | Init-Parameter des Servlets und `Application.getProperties()`. Init-Parameter haben Vorrang |
| Client ohne OSGi | `ClientBuilder.property(...)` und die Methoden des Builders |

SJRWS liest keine eigenen System Properties und keine Umgebungsvariablen. Die einzigen System Properties stehen unter [Einstellungen des JDK-Servers](#einstellungen-des-jdk-servers).

## Regeln für alle Werte

- Alles hat einen Standardwert. Ein leerer Wert zählt wie ein fehlender.
- Zahlen dürfen Zahlen oder Strings sein. Im OSGi Configurator schreibt man `"sjrws.port:Integer": 8080` oder `"sjrws.port": "8080"`.
- Schalter sind `true` oder `false`, Groß- und Kleinschreibung egal. Jeder andere Wert ist ein Fehler, damit ein Tippfehler keinen Schutz abschaltet.
- Listen sind ein Array, eine Collection oder ein String mit Kommas.
- **Ein ungültiger Wert wird nie stillschweigend ersetzt.** Die Meldung nennt die Eigenschaft, zum Beispiel `sjrws.port is not in the range from 0 to 65535`, `sjrws.max.requests is not a number` oder `sjrws.security.headers is neither true nor false`.

Was bei einem ungültigen Wert passiert:

| Wo | Folge |
|---|---|
| Whiteboard, erste Konfiguration | Die Komponente wird nicht aktiv, es gibt keinen Server und keinen `JakartarsServiceRuntime`. Die Meldung steht im Log von Declarative Services |
| Whiteboard, geänderte Konfiguration | Der Server läuft mit der vorherigen weiter. Im Log steht `ERROR`: `The new configuration of org.gecko.sjrws.whiteboard is not valid, the previous one is kept: …` |
| Benannter Client in OSGi | Den Client gibt es nicht als Service. Er steht mit der Meldung im DTO des `JakartarsClientRuntime` und im Log, siehe [Clients](./osgi-client#fehler-finden) |
| `SeBootstrap.start` | Die zurückgegebene `CompletionStage` endet mit der `IllegalArgumentException` |
| `ClientBuilder.build()` | wirft die `IllegalArgumentException` |

## Server

Die Namen sind Konstanten in `org.gecko.sjrws.server.transport.ServerOptions` im Bundle `server`.

### Adresse und Pfad

| Eigenschaft | Standard | Bereich | Bedeutung |
|---|---|---|---|
| `sjrws.host` | `localhost` | Name oder Adresse | Adresse, an der der Server lauscht. `0.0.0.0` für alle |
| `sjrws.port` | `8080` | `0` bis `65535` | `0` wählt einen freien Port |
| `sjrws.context.path` | leer | Pfad | nur Whiteboard: Pfad vor allen Anwendungen. Führende und schließende `/` sowie ein `/*` am Ende werden entfernt |
| `sjrws.allowed.hosts` | siehe unten | Liste | erlaubte Namen im `Host`-Header, `*` für alle. Sonst 421 |

| Eigenschaft | Warum dieser Standard | Wann ändern, und was es kostet |
|---|---|---|
| `sjrws.host` | Ein Dienst, den niemand konfiguriert hat, ist nicht aus dem Netz erreichbar | `0.0.0.0` oder eine feste Adresse für Zugriffe von anderen Rechnern und in jedem Container. Danach ist der Server ohne weiteren Schutz im Netz: Anmeldung, TLS und `sjrws.allowed.hosts` prüfen |
| `sjrws.port` | üblicher Port für HTTP ohne besondere Rechte | bei einem Konflikt oder für mehrere Server. Mit `0` steht der gewählte Port nur in `osgi.jakartars.endpoint`, Clients müssen ihn dort lesen. Mit TLS ist `8443` üblich, ohne OSGi ist das der Standard |
| `sjrws.context.path` | Ohne Angabe liegt jede Anwendung genau unter ihrem `osgi.jakartars.application.base` | wenn mehrere Dienste sich eine Adresse teilen oder beim [Umstieg](./migration), dort war `/rest` die Vorgabe. Alle Adressen ändern sich, Clients bekommen sonst 404 |
| `sjrws.allowed.hosts` | schützt einen Server auf Loopback vor DNS-Rebinding: Eine fremde Webseite kann den Browser sonst an `localhost` schicken | hinter einem Reverse Proxy auf demselben Rechner den öffentlichen Namen eintragen. Für einen Server im Netz die echten Namen eintragen, wenn Browser ihn benutzen. `*` schaltet die Prüfung ab |

::: warning Nur vom selben Rechner erreichbar
In der Voreinstellung lauscht der Server auf `localhost`. **In einem Container ist er damit von außen nicht erreichbar**, auch wenn der Port freigegeben ist. Für Zugriffe aus dem Netz setzt man `sjrws.host=0.0.0.0`. Beim Start steht im Log, wenn der Server nur lokal erreichbar ist.
:::

Der Standard von `sjrws.allowed.hosts` hängt von `sjrws.host` ab:

- Lauscht der Server nur auf Loopback, sind im `Host`-Header nur `localhost`, `127.0.0.1`, `[::1]`, `::1` und die eingestellte Adresse erlaubt. Es zählt die Adresse und nicht ihre Schreibweise: auch `127.0.0.2`, `0:0:0:0:0:0:0:1` oder ein Name, der auf eine solche Adresse zeigt, sind Loopback.
- Lauscht er an einer anderen Adresse, ist jeder Name erlaubt.
- Ein Request mit einem anderen Namen bekommt 421. Ein Port im `Host`-Header und die Groß- und Kleinschreibung spielen keine Rolle. Geprüft wird nur ein vorhandener `Host`-Header. Mehrere `Host`-Header oder einer mit unerlaubten Zeichen führen zu 400.
- Steht ein Reverse Proxy auf demselben Rechner davor, gehört der öffentliche Name in `sjrws.allowed.hosts`.

### Grenzen

| Eigenschaft | Standard | Bereich | Bedeutung |
|---|---|---|---|
| `sjrws.max.entity.size` | `1048576` | ab `0`, Bytes | größter Body eines Requests, darüber 413 |
| `sjrws.max.header.size` | `32768` | `1024` bis `1048576`, Bytes | alle Header eines Requests zusammen |
| `sjrws.max.requests` | `64` | ab `1` | gleichzeitig bearbeitete Requests. Weitere warten bis zu einer Sekunde, dann gibt es 503 mit `Retry-After: 1` |
| `sjrws.max.suspended` | `64` | ab `0` | Requests, die ohne Thread auf ihre Antwort warten, und Event-Streams zusammen. Weitere bekommen 503 mit `Retry-After: 1`, `0` lässt keine zu. Siehe [unten](#wartende-requests-und-event-streams) |
| `sjrws.max.connections` | `256` | ab `1` | offene Verbindungen. Weitere werden nicht angenommen oder sofort geschlossen |

| Eigenschaft | Warum dieser Standard | Wann ändern, und was es kostet |
|---|---|---|
| `sjrws.max.entity.size` | Ein Megabyte reicht für JSON und Formulare. Die Grenze schützt den Speicher: Wer einen Body als `String`, `byte[]` oder Objekt liest, hält ihn ganz im Heap | erhöhen für Uploads. Im ungünstigsten Fall liegen `sjrws.max.requests` × `sjrws.max.entity.size` Bytes gleichzeitig im Heap, mit den Standardwerten 64 MiB. Objekte aus einem Body brauchen mehr als der Body selbst. Große Uploads deshalb als `InputStream` lesen. Ein Formular darf höchstens 1000 Parameter haben, darüber gibt es 400; wer mehr braucht, liest das Entity als `String` oder `InputStream`. Auf kleinen Geräten senken, zum Beispiel auf `65536`. Mit `0` sind nur leere Bodies erlaubt |
| `sjrws.max.header.size` | Die Header liegen im Speicher, bevor die Anwendung den Request sieht. 32 KiB reichen für Cookies und Tokens üblicher Größe | erhöhen, wenn Clients große Tokens oder viele Cookies senden und 431 bekommen (beim Server des JDK: Verbindung ohne Antwort geschlossen). Jede Verbindung kann so viel Speicher belegen, also zusammen mit `sjrws.max.connections` betrachten |
| `sjrws.max.requests` | Jeder bearbeitete Request braucht einen virtuellen Thread und den Speicher für seinen Body und sein Ergebnis. 64 hält die Last begrenzt, eine schnelle Absage ist besser als ein voller Heap | erhöhen, wenn Clients 503 mit `Retry-After: 1` bekommen, obwohl Prozessor und Speicher frei sind, etwa weil die Requests lange auf eine Datenbank warten. Der Heap muss dann für mehr gleichzeitige Bodies reichen (siehe `sjrws.max.entity.size`). Auf einem kleinen Gerät mit `-Xmx32m` senken, zum Beispiel auf `16`, siehe [Ressourcenverbrauch](./resources#einstellungen-fur-kleine-gerate) |
| `sjrws.max.suspended` | Wartende Requests und Event-Streams brauchen keinen Thread, aber je eine Verbindung und Speicher. Ohne Grenze könnten beliebig viele den Speicher füllen | erhöhen, wenn viele Clients gleichzeitig einen Event-Stream offen halten oder lange auf Antworten warten. Jeder belegt eine der `sjrws.max.connections`, diese also mit erhöhen. `0`, wenn die Anwendung weder `AsyncResponse` noch `CompletionStage` noch SSE benutzt |
| `sjrws.max.connections` | Jede Verbindung kostet einen Socket und Puffer des Webservers. 256 lassen neben den bearbeiteten und den wartenden Requests (64 + 64) Platz für unbenutzte Keep-Alive-Verbindungen | erhöhen bei vielen Clients mit Keep-Alive oder vielen Event-Streams. Mindestens `sjrws.max.requests` + `sjrws.max.suspended`. Die Grenze für offene Dateien des Prozesses muss dazu passen. Auf kleinen Geräten senken, zum Beispiel auf `32` |

**Was mit dem Rest eines abgelehnten Requests geschieht:** Sendet ein Client noch, während der Server schon abgelehnt hat (zum Beispiel mit 413), liest der Server den Rest und verwirft ihn, ohne ihn zu speichern. So kommt die Antwort beim Client an, statt dass ein Zurücksetzen der Verbindung sie überholt. Das Verwerfen endet nach 64 MiB oder nach `sjrws.request.timeout`, dann wird die Verbindung geschlossen. Jetty, Netty und das Servlet senden die Antwort zuerst und verwerfen danach. Der Server des JDK kann das nicht: Er antwortet erst, wenn der Client fertig gesendet hat oder eine der beiden Grenzen erreicht ist. Im Servlet Whiteboard gilt statt `sjrws.request.timeout` die Zeitgrenze des Containers.

### Zeitlimits

Alle Werte sind Sekunden.

| Eigenschaft | Standard | Bereich | Bedeutung |
|---|---|---|---|
| `sjrws.request.timeout` | `30` | `1` bis `86400` | bis ein Request mit Headern und Body ganz empfangen sein muss. Genauso lange wartet der Server jeweils darauf, dass der Client den nächsten Teil der Antwort abnimmt. Danach schließt er die Verbindung. Bei Jetty gilt dafür `sjrws.idle.timeout`. Für die ganze Antwort gibt es keine Frist |
| `sjrws.idle.timeout` | `30` | `1` bis `86400` | so lange bleibt eine unbenutzte Verbindung offen. In diesem Abstand bekommt ein stiller Event-Stream eine Kommentarzeile |
| `sjrws.suspend.timeout` | `60` | `0` bis `86400` | danach bekommt ein wartender Request ohne eigenes Zeitlimit 503, `0` für kein Limit |
| `sjrws.shutdown.timeout` | `5` | `0` bis `3600` | so lange bekommen laufende Requests beim Stoppen noch. Neue Requests werden in dieser Zeit abgelehnt. Wartende Requests bekommen sofort 503, Event-Streams werden beendet |

| Eigenschaft | Warum dieser Standard | Wann ändern, und was es kostet |
|---|---|---|
| `sjrws.request.timeout` | schützt vor Clients, die absichtlich langsam senden oder lesen und so Verbindungen und Requests belegen | erhöhen, wenn große Uploads über langsame Leitungen in 30 Sekunden nicht fertig werden. Downloads dürfen länger dauern, solange der Client stetig liest. Ein langsamer Client hält seine Verbindung dann entsprechend länger |
| `sjrws.idle.timeout` | Eine unbenutzte Verbindung belegt eine der `sjrws.max.connections`. 30 Sekunden decken Clients ab, die in kurzen Abständen fragen | erhöhen, wenn Clients seltener fragen und der neue Verbindungsaufbau stört, etwa mit TLS. Senken, wenn die Verbindungen knapp sind |
| `sjrws.suspend.timeout` | Eine Anwendung, die eine `AsyncResponse` nie fortsetzt, würde Request und Verbindung für immer halten | erhöhen für Long Polling, das länger als eine Minute warten darf, oder dort `AsyncResponse.setTimeout` setzen. Mit `0` erkennt niemand vergessene Requests, sie belegen ihren Platz in `sjrws.max.suspended` weiter |
| `sjrws.shutdown.timeout` | Fünf Sekunden reichen für übliche Requests und halten das Stoppen kurz | erhöhen, wenn Requests länger laufen und nicht abgebrochen werden dürfen. Das Stoppen des Whiteboards, jede Änderung der Konfiguration und das Abmelden eines Service warten dann bis zu so lange, das Stoppen insgesamt höchstens doppelt so lange, siehe [Dynamik](./dynamics) |

Abweichungen je Transport stehen unter [Eigene Transporte](./transport#unterschiede-der-mitgelieferten-transporte).

### Sicherheit

| Eigenschaft | Standard | Bereich | Bedeutung |
|---|---|---|---|
| `sjrws.security.headers` | `true` | `true`, `false` | setzt Header, die die Anwendung nicht selbst gesetzt hat |
| `sjrws.tls.*` | aus | | siehe [TLS](#tls) |

Gesetzt werden `X-Content-Type-Options: nosniff`, `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`, `Referrer-Policy: no-referrer` und mit TLS `Strict-Transport-Security: max-age=31536000`. `Cache-Control: no-store` kommt dazu, wenn die Antwort weder `ETag` noch `Last-Modified` noch `Expires` hat.

| Eigenschaft | Warum dieser Standard | Wann ändern, und was es kostet |
|---|---|---|
| `sjrws.security.headers` | Die Header verhindern, dass ein Browser Antworten falsch deutet, einbettet oder speichert. Antworten können persönliche Daten enthalten | einzelne Header setzt die Anwendung selbst, dann bleibt ihr Wert. Auf `false` nur, wenn ein Proxy davor alle Header setzt. Sonst fehlt der Schutz in jeder Antwort |

### Nur bestimmte Transporte

| Eigenschaft | Standard | Bereich | Bedeutung |
|---|---|---|---|
| `sjrws.netty.threads` | `2`, bei einem Prozessor `1` | `1` bis `1024` | nur `server.netty` im Whiteboard: Anzahl der I/O-Threads |
| `sjrws.session.shared` | `false` | `true`, `false` | nur `server.servlet` im Whiteboard: alle Anwendungen teilen sich einen Servlet-Kontext und die [Sessions](./osgi#sessions) |
| `osgi.http.whiteboard.*` | keine | | nur `server.servlet` im Whiteboard: werden an die Servlets und Kontexte weitergereicht, zum Beispiel `osgi.http.whiteboard.target`. Der Filter in `osgi.http.whiteboard.target` wählt zugleich die `HttpServiceRuntime`, deren Adressen in `osgi.jakartars.endpoint` stehen |

| Eigenschaft | Warum dieser Standard | Wann ändern, und was es kostet |
|---|---|---|
| `sjrws.netty.threads` | Zwei reichen, weil die Requests in virtuellen Threads laufen und die I/O-Threads nur Daten weiterreichen. In der Lastmessung brachte der zweite bei Uploads und Event-Streams mehr als die Hälfte dazu, vier brachten in den meisten Fällen kaum mehr | `1` spart einen Plattform-Thread mit seinem Stack; erhöhen bei sehr vielen Event-Streams |
| `sjrws.session.shared` | Eigene Kontexte trennen die Sessions der Anwendungen, wie es die Spezifikation verlangt | nur, wenn mehrere Anwendungen eine Anmeldung per Session teilen müssen. Eine Schwachstelle in einer Anwendung betrifft dann die Sessions aller |
| `osgi.http.whiteboard.*` | Ohne Angabe liegen die Servlets in jedem Servlet Whiteboard des Frameworks | `osgi.http.whiteboard.target`, wenn es mehrere gibt und die Anwendungen nur in einem erreichbar sein sollen. `osgi.http.whiteboard.context.select` legt alle Anwendungen in einen vorhandenen Kontext, sie teilen sich dann die Sessions wie mit `sjrws.session.shared` |

Eine geänderte `osgi.http.whiteboard.*`-Eigenschaft wirkt wie jede Einstellung des Servers sofort: Die Servlets werden mit den neuen Eigenschaften neu angemeldet, laufende Requests bekommen `sjrws.shutdown.timeout`.

Passt der Filter in `osgi.http.whiteboard.target` auf keinen `HttpServiceRuntime` mit einer Adresse, startet das Whiteboard nicht: Es gibt keinen `JakartarsServiceRuntime`, und im Log steht einmal eine `WARNING`. Sobald ein passender `HttpServiceRuntime` erscheint, startet es ohne weiteres Zutun. Ändern sich die Adressen der ausgewählten `HttpServiceRuntime`, kommt einer hinzu oder fällt einer weg, startet der Server des Whiteboards neu und veröffentlicht die neuen Adressen. Haben die ausgewählten `HttpServiceRuntime` verschiedene Kontextpfade, stehen nur die Adressen mit dem Pfad des ersten in `osgi.jakartars.endpoint`, dazu eine `WARNING`.

### Was in welcher Variante gilt

| Eigenschaft | eigener Server im Whiteboard | Servlet Whiteboard und `RestServlet` | `SeBootstrap` |
|---|---|---|---|
| `sjrws.host`, `sjrws.port` | ja | nein, der Container entscheidet | über `host(...)` und `port(...)` |
| `sjrws.context.path` | ja | im Servlet Whiteboard ja, hinter dem Pfad des Containers. `RestServlet`: das Mapping des Servlets | über `rootPath(...)`, als `property` ohne Wirkung |
| `sjrws.allowed.hosts` | ja | nur, wenn gesetzt | ja |
| `sjrws.max.entity.size`, `sjrws.max.requests`, `sjrws.max.suspended`, `sjrws.suspend.timeout`, `sjrws.security.headers` | ja | ja | ja |
| `sjrws.max.header.size`, `sjrws.max.connections`, `sjrws.request.timeout` | ja | nein, der Container entscheidet | ja |
| `sjrws.idle.timeout` | ja | nur der Abstand der Kommentarzeilen in Event-Streams | ja |
| `sjrws.shutdown.timeout` | ja | ja | ja, so lange wartet `stop()` auf laufende Requests |
| `sjrws.tls.*` | ja | nein, der Container entscheidet. Im Servlet Whiteboard abgelehnt: Das Whiteboard startet nicht und nennt die Eigenschaften in einer `WARNING` | über `protocol("HTTPS")`, `sslContext(...)` und `sslClientAuthentication(...)`. `sjrws.tls.*` wird mit einer `IllegalArgumentException` abgelehnt |
| `sjrws.netty.threads` | ja, mit `server.netty` | | nein |

In einem Servlet-Container entscheidet der Container über Adresse, Verbindungen, Zeitlimits, die Größe der Header und TLS. Seine Threads warten bei erreichtem `sjrws.max.requests` nicht eine Sekunde, sondern bekommen sofort 503, es sei denn, der Container bearbeitet Requests in virtuellen Threads. Im Servlet Whiteboard von OSGi meldet `server.servlet` ein Servlet mit dem Muster `/*` im Standard-Kontext an, das Requests ohne passende Anwendung mit 404 beantwortet, und je Anwendung einen eigenen Kontext. Mit `sjrws.context.path` liegt auch dieses Servlet in einem eigenen Kontext unter diesem Pfad: SJRWS belegt dann nur Pfade darunter, und Servlets anderer im selben Container, auch eines mit dem Muster `/*`, behalten alle übrigen. Ohne `sjrws.context.path` konkurriert es mit einem solchen Servlet um `/*`, und nach den Regeln des Servlet Whiteboards gewinnt der Service mit dem höheren Ranking, bei gleichem der ältere. Die Namen der Servlets und Kontexte beginnen mit `sjrws.` und sind je Whiteboard eindeutig.

### Grenze je Anwendung {#grenze-je-anwendung}

`sjrws.max.requests` gilt für den ganzen Server. Eine Anwendung mit langsamen Requests kann deshalb alle Plätze belegen, und die anderen Anwendungen bekommen 503. Dagegen hilft eine eigene Grenze für diese Anwendung:

| Name | Standard | Erlaubt | Bedeutung |
|---|---|---|---|
| `sjrws.application.max.requests` | keine eigene Grenze | ab `1` | so viele Requests dieser Anwendung werden gleichzeitig bearbeitet. Weitere bekommen sofort 503 mit `Retry-After: 1` |

- **Wo sie steht:** in `Application.getProperties()`, in OSGi auch als Service-Property der Anwendung. Sie ist keine Einstellung des Servers.
- **Was zählt:** wie bei `sjrws.max.requests` ein Request, solange ein Thread für ihn arbeitet. Wartende Requests und Event-Streams zählen nicht mehr, sobald ihre Methode zurückgekehrt ist.
- **Kein Warten:** Anders als an der Grenze des Servers wartet ein Request hier nicht eine Sekunde auf einen Platz, denn währenddessen würde er einen Platz des Servers belegen.
- **Zusätzlich, nicht stattdessen:** Die Grenze des Servers gilt weiter. Sinnvoll ist ein Wert unter `sjrws.max.requests`.
- **Ungültiger Wert:** Die Anwendung startet nicht, in OSGi steht sie mit der Ursache unter den fehlgeschlagenen Anwendungen. Ein Tippfehler soll die Grenze nicht unbemerkt aufheben.
- **Im Log:** Wird die Grenze zum ersten Mal erreicht, steht dort einmal eine Warnung mit dem Pfad der Anwendung.

::: warning Standardanwendung des Whiteboards
Die Standardanwendung `.default`, zu der alle Resources ohne `osgi.jakartars.application.select` gehören, hat keine eigenen Service-Properties. Für sie lässt sich die Grenze deshalb nicht in der Konfiguration des Whiteboards setzen.

Als Ausweg registriert man eine eigene Anwendung unter dem Namen `.default`. Sie ersetzt die des Whiteboards und trägt die Grenze als Service-Property:

```java
@Component(service = Application.class, property = "sjrws.application.max.requests:Integer=16")
@JakartarsName(".default")
@JakartarsApplicationBase("/")
public class DefaultApplication extends Application {
}
```

Die Resources und Extensions bleiben, wie sie sind. Was beim Ersetzen der Standardanwendung gilt, steht unter [Die Standardanwendung](./osgi#die-standardanwendung).
:::

### Wartende Requests und Event-Streams

Ein Request mit `@Suspended AsyncResponse`, eine Methode, die eine `CompletionStage` zurückgibt, und ein Event-Stream (SSE) brauchen keinen Thread, solange sie warten. Sie zählen deshalb nicht zu `sjrws.max.requests`, sobald ihre Methode zurückgekehrt ist. Wenige Clients, die lange warten, halten so die übrigen Requests nicht auf. Damit beliebig viele von ihnen nicht den Speicher füllen, haben sie mit `sjrws.max.suspended` eine eigene Grenze. Ist sie erreicht, wird die Methode nicht aufgerufen, der Client bekommt 503 mit `Retry-After: 1`, und im Log steht das einmal als `WARNING`. Gleichzeitig offen sind also höchstens `sjrws.max.requests` + `sjrws.max.suspended` Requests.

Eine Anwendung, die eine `AsyncResponse` nie fortsetzt oder eine `CompletionStage` nie abschließt, würde Request und Verbindung für immer halten. Nach `sjrws.suspend.timeout` Sekunden bekommt der Client deshalb 503, und im Log steht eine `WARNING` mit der Methode. Ein `TimeoutHandler` wird wie bei jedem Zeitlimit gefragt. Setzt die Anwendung mit `AsyncResponse.setTimeout` ein eigenes Zeitlimit, gilt nur dieses, auch `setTimeout(0, …)` für keines. Für Event-Streams gibt es kein Zeitlimit.

Schreibt eine Anwendung ihren Event-Stream selbst, indem sie eine `AsyncResponse` mit einem `StreamingOutput` und dem Typ `text/event-stream` fortsetzt, erreicht jedes `flush()` den Client sofort. Ein solcher Stream endet nicht von selbst. Wird sein Service abgemeldet, seine Anwendung entfernt oder der Server gestoppt, scheitert deshalb das nächste `write` oder `flush` mit einer `IOException`, so wie ein `SseEventSink` dann geschlossen wird. Ein Stream, der gerade nichts schreibt, bemerkt es erst mit dem nächsten Schreiben. Ein `StreamingOutput` mit anderem Typ gilt als gewöhnliche Antwort und bekommt `sjrws.shutdown.timeout`.

Jedes Event, das eine Anwendung mit `SseEventSink.send` sendet, erreicht den Client ebenfalls sofort, und die zurückgegebene `CompletionStage` ist erst danach abgeschlossen. Nur Events, die schon warten, während der Client das vorige noch abnimmt, etwa bei einem `SseBroadcaster` mit einem langsamen Client, gehen gemeinsam mit einem `flush` hinaus, jeweils bis 8 KiB. Auf ein Event, das noch nicht gesendet wurde, wird nie gewartet.

Schließt der Client die Verbindung, während sein Request wartet, wird der Request beendet: `ConnectionCallback` und `CompletionCallback` werden aufgerufen, `resume` liefert danach `false`, und alles, was der Request hielt, wird freigegeben. Ein Event-Stream wird geschlossen, `SseEventSink.isClosed()` liefert `true`. Sofort bemerkt das nur `server.netty`. Der Server des JDK, Jetty und die üblichen Servlet-Container lesen eine Verbindung nicht, während ihr Request bearbeitet wird, und erfahren es erst beim Schreiben. Dort endet ein wartender Request spätestens mit seinem Zeitlimit, und in einen Event-Stream ohne Events schreibt SJRWS alle `sjrws.idle.timeout` Sekunden eine Kommentarzeile, die Clients ignorieren. Schlägt das fehl, ist der Stream beendet.

### Ohne OSGi

```java
SeBootstrap.Configuration configuration = SeBootstrap.Configuration.builder()
		.host("0.0.0.0").port(8080).rootPath("api")
		.property("sjrws.max.entity.size", 10_000_000)
		.build();
SeBootstrap.start(App.class, configuration);
```

Adresse, Port, Pfad und TLS kommen aus den Methoden der Jakarta-API. Als `property` gelesen werden `sjrws.max.entity.size`, `sjrws.max.header.size`, `sjrws.max.requests`, `sjrws.max.suspended`, `sjrws.suspend.timeout`, `sjrws.max.connections`, `sjrws.request.timeout`, `sjrws.idle.timeout`, `sjrws.shutdown.timeout`, `sjrws.allowed.hosts` und `sjrws.security.headers`. Andere Namen haben hier keine Wirkung, auch `sjrws.host`, `sjrws.port`, `sjrws.context.path` und `sjrws.netty.threads` nicht. Eine `sjrws.tls.*`-Eigenschaft wird abgelehnt, damit niemand TLS für eingeschaltet hält: TLS schaltet hier nur `protocol("HTTPS")` ein, mit `sslContext(...)` und `sslClientAuthentication(...)`. Ohne Angabe ist der Port `8080`, mit `protocol("HTTPS")` ist er `8443`.

Ein `RestServlet` in einem Servlet-Container liest dieselben Namen aus seinen Init-Parametern und aus `Application.getProperties()`, siehe [Erste Schritte](./getting-started#servlet-container).

### Mit OSGi

Dieselben Namen stehen in der Konfiguration mit der PID `org.gecko.sjrws.whiteboard`, siehe [Whiteboard](./osgi) und die Beispiele unter [Betrieb](./operations#varianten).

- Eigenschaften, deren Name nicht mit `sjrws.`, `.`, `service.` oder `component.` beginnt, veröffentlicht das Whiteboard als Service Properties am `JakartarsServiceRuntime`. Damit wählt `osgi.jakartars.whiteboard.target` ein Whiteboard aus. Die `sjrws.*`-Eigenschaften werden nie veröffentlicht, denn sie können Passwörter enthalten und jedes Bundle kann Service Properties lesen.
- Ändern sich nur diese veröffentlichten Eigenschaften, läuft der Server weiter. Jede Änderung an `sjrws.*` startet ihn neu.

## TLS

Die Einstellungen sind für Server und Client gleich, nur der Präfix unterscheidet sich: `sjrws.tls.` für den Server und `sjrws.client.tls.` für den Client. Gelesen werden sie von `org.gecko.sjrws.spi.TlsOptions` im Bundle `common`. Beispiele und der Zugriff auf Client-Zertifikate stehen unter [TLS](./tls).

| Eigenschaft | Standard | Bereich | Bedeutung |
|---|---|---|---|
| `keystore` | keiner | Pfad | Schlüssel und Zertifikat. Schaltet beim Server TLS ein |
| `keystore.type` | `PKCS12` | Typ eines `KeyStore` | Format der Datei |
| `keystore.password` | keines | | Passwort des Key Store und des Schlüssels |
| `keystore.password.file` | keine | Pfad | Datei, in der nur das Passwort steht. Hat Vorrang vor `keystore.password` |
| `truststore` | Zertifizierungsstellen des JDK | Pfad | wem vertraut wird |
| `truststore.type` | `PKCS12` | Typ eines `KeyStore` | Format der Datei |
| `truststore.password`, `truststore.password.file` | keines | | wie beim Key Store |
| `client.auth` | `none` | `none`, `optional`, `mandatory` | nur Server: Clients weisen sich mit einem Zertifikat aus. Braucht `truststore` |
| `protocols` | `TLSv1.3,TLSv1.2` | Liste aus diesen beiden | erlaubte Versionen |
| `ciphers` | die des JDK | Liste | erlaubte Cipher Suites |

| Eigenschaft | Warum dieser Standard | Wann ändern, und was es kostet |
|---|---|---|
| `keystore` | Ohne Schlüssel gibt es kein TLS. Der Server spricht dann HTTP | setzen, sobald der Server nicht nur auf Loopback lauscht und kein Proxy TLS übernimmt. Beim Client nur für ein Client-Zertifikat |
| `keystore.type`, `truststore.type` | PKCS12 ist das Standardformat des JDK | `JKS` für alte Dateien |
| `keystore.password`, `truststore.password` | | nur für Tests. Die Konfiguration ist oft lesbar abgelegt |
| `keystore.password.file`, `truststore.password.file` | | im Betrieb: Die Datei bekommt eigene Zugriffsrechte, und das Passwort steht nicht in der Konfiguration. Leerzeichen und Zeilenenden am Rand werden entfernt |
| `truststore` | Der Client vertraut damit üblichen öffentlichen Zertifikaten | Client: für eine eigene Zertifizierungsstelle oder ein selbst ausgestelltes Zertifikat. Server: nötig für `client.auth`, mit den Zertifikaten der erlaubten Clients oder ihrer Zertifizierungsstelle |
| `client.auth` | Die meisten Server melden Benutzer anders an | `mandatory`, wenn nur bekannte Geräte zugreifen dürfen. `optional`, wenn die Anwendung selbst entscheidet. Ohne `truststore` startet der Server nicht, sonst würde jedes Zertifikat einer öffentlichen Zertifizierungsstelle genügen |
| `protocols` | Ältere Versionen sind unsicher | auf `TLSv1.3` einschränken, wenn alle Clients es können. Andere Werte werden abgelehnt |
| `ciphers` | Die Auswahl des JDK ist aktuell und wird mit ihm gepflegt | nur für eine Vorgabe von außen. Eine zu enge Liste schließt Clients aus. Der Server bevorzugt immer seine eigene Reihenfolge |

Was bei Fehlern passiert:

| Lage | Folge |
|---|---|
| eine `sjrws.tls.*`-Eigenschaft ist gesetzt, aber `sjrws.tls.keystore` fehlt | `A server needs a key store: sjrws.tls.keystore`, der Server startet nicht |
| `client.auth` ohne `truststore` | Meldung mit dem Grund, der Server startet nicht |
| Store oder Passwortdatei nicht lesbar, falsches Format oder Passwort | Die Meldung nennt die betroffene Eigenschaft. Es gibt keine unverschlüsselte Verbindung als Ersatz |
| andere Version in `protocols` | `Only these protocols are secure: [TLSv1.3, TLSv1.2]` |

Die Passwörter bleiben nach dem Laden nicht im Speicher des Servers.

## Client {#client}

Die Namen sind Konstanten in `org.gecko.sjrws.client.transport.ClientOptions` im Bundle `client`.

| Eigenschaft | Standard | Bereich | Bedeutung |
|---|---|---|---|
| `sjrws.client.connect.timeout` | `10000` | `0` bis `2147483647`, Millisekunden | Zeit für den Aufbau der Verbindung, `0` für kein Limit |
| `sjrws.client.read.timeout` | `30000` | `0` bis `2147483647`, Millisekunden | bis zu den Headern der Antwort, danach für jedes einzelne Warten auf Daten des Bodys. `0` für kein Limit |
| `sjrws.client.min.data.rate` | `256` | `0` bis `2147483647`, Bytes je Sekunde | so viel muss der Body einer Antwort mindestens liefern, `0` für kein Limit. Gilt nicht für Event-Streams, nach denen der Request gefragt hat |
| `sjrws.client.total.timeout` | `0` | `0` bis `2147483647`, Millisekunden | vom Senden bis zum vollständig gelesenen Body, `0` für kein Limit. Bei einem Event-Stream nur bis zu seinen Headern |
| `sjrws.client.max.entity.size` | `8388608` | `0` bis `2147483647`, Bytes | größter Body einer Antwort, den der Client im Speicher sammelt |
| `sjrws.client.proxy` | keiner | `host:port` | HTTP-Proxy |
| `sjrws.client.transport` | siehe [Transporte](#transporte) | `jdk`, `apache`, `jetty`, `netty` oder der Name eines eigenen | welcher Transport benutzt wird |
| `sjrws.client.shutdown.timeout` | `5` | `0` bis `3600`, Sekunden | nur für konfigurierte Clients in OSGi: so lange warten das Abmelden einer Extension und das Ersetzen eines Clients auf laufende Aufrufe |
| `sjrws.client.tls.*` | JDK | | siehe [TLS](#tls) |

| Eigenschaft | Warum dieser Standard | Wann ändern, und was es kostet |
|---|---|---|
| `sjrws.client.connect.timeout` | Ein nicht erreichbarer Server soll den Aufrufer nicht minutenlang aufhalten | senken im lokalen Netz, damit Ausfälle schnell auffallen. Erhöhen über Mobilfunk. Mit `0` setzt SJRWS kein Limit |
| `sjrws.client.read.timeout` | Ein Server, der nicht antwortet, soll keinen Thread und keine Verbindung für immer halten | erhöhen, wenn der Server für eine Antwort länger rechnet. Der Aufrufer wartet im Fehlerfall entsprechend länger |
| `sjrws.client.min.data.rate` | Der Read-Timeout begrenzt nur jedes einzelne Warten. Ein Server, der alle paar Sekunden ein Byte schickt, hielte den Aufruf sonst beliebig lange offen | senken oder `0` für Streams, die absichtlich selten wenige Bytes liefern. Dann schützt nur noch `sjrws.client.total.timeout` |
| `sjrws.client.total.timeout` | nicht gesetzt, weil es auch große Downloads beenden würde, die vorankommen | setzen, wenn ein Aufruf eine feste Frist hat. Auch Antworten, die langsam, aber stetig ankommen, werden dann abgebrochen |
| `sjrws.client.max.entity.size` | Ein Server kann mehr schicken, als in den Heap passt. 8 MiB reichen für übliche Antworten | erhöhen für große Antworten, die als `String`, `byte[]` oder Objekt gelesen werden. So viel Heap braucht jeder Aufruf, der gleichzeitig läuft. Besser als `InputStream` lesen, das hat keine Grenze. Auf kleinen Geräten senken |
| `sjrws.client.proxy` | Ohne Angabe verbindet sich der Client direkt mit dem Server | setzen, wenn der Server nur über einen Proxy erreichbar ist. Ein falscher Wert wird mit `sjrws.client.proxy is not a host with a port` abgelehnt |
| `sjrws.client.transport` | `jdk` braucht keine weiteren Bibliotheken | setzen, wenn mehrere Transporte installiert sind und nicht `jdk` gemeint ist. Fehlt der genannte, funktioniert der Client nicht |
| `sjrws.client.shutdown.timeout` | Laufende Aufrufe sollen mit den Extensions enden, mit denen sie begonnen haben. Fünf Sekunden halten das Abmelden kurz | erhöhen, wenn Aufrufe länger laufen. Das Abmelden einer Extension und eine geänderte Konfiguration warten je Client bis zu so lange |

```java
Client client = ClientBuilder.newBuilder()
		.connectTimeout(2, TimeUnit.SECONDS)
		.property("sjrws.client.proxy", "proxy.example.com:3128")
		.build();
```

Werte aus den Methoden des Builders haben Vorrang. Der Client folgt keinen Redirects und speichert keine Cookies.

In OSGi kommen für einen konfigurierten Client zwei Eigenschaften ohne Präfix dazu, siehe [Clients und Client-Bindung](./osgi-client):

| Eigenschaft | Standard | Bedeutung |
|---|---|---|
| `name` | der Teil der PID nach `~` | Name des Clients, steht als `osgi.jakartars.client.name` an seinen Services |
| `extension.filters` | keine | ein oder mehrere Filter für Extensions. Den Client gibt es nur, solange es zu jedem Filter eine Extension gibt. Ein ungültiger Filter macht die Konfiguration ungültig |

Der Standard-Client `.default` ist nicht konfigurierbar. Alle anderen Eigenschaften einer Client-Konfiguration, deren Name nicht mit `sjrws.`, `.`, `service.` oder `component.` beginnt, stehen als Service Properties an `Client` und `ClientBuilder`.

### Grenzen für Antworten

Ein Server kann mehr schicken, als in den Speicher passt, oder nie fertig werden. Deshalb gilt:

- `sjrws.client.max.entity.size` begrenzt alles, was der Client selbst sammelt: `readEntity(String.class)`, `byte[]`, JSON und jeden anderen Typ, außerdem `bufferEntity()`. Ist der Body größer, gibt es eine `ProcessingException`, und die Verbindung wird geschlossen. Kündigt der Server mit `Content-Length` schon mehr an, wird nichts davon gelesen. Entpackt ein Interceptor den Body, gilt die Grenze auch für die entpackte Größe. Was die Anwendung selbst als `InputStream` oder `Reader` liest, hat keine Grenze.
- Wirft ein Aufruf wie `get(String.class)` wegen des Status eine `WebApplicationException`, enthält deren Response höchstens die ersten 64 KiB des Bodys, und nur das, was innerhalb des Read-Timeouts ankommt. Der Rest wird verworfen.
- Der Read-Timeout begrenzt nur jedes einzelne Warten. Gegen einen Server, der alle paar Sekunden ein Byte schickt und den Aufruf so offen hält, gibt es `sjrws.client.min.data.rate`: Liefert der Body weniger als so viele Bytes je Sekunde, wird der Aufruf mit einer `ProcessingException` beendet. Gezählt wird nur die Zeit, in der der Client auf den Server wartet, und erst, wenn diese Wartezeit den Read-Timeout überschreitet (ohne Read-Timeout 30 Sekunden). Ein großer Download, der vorankommt, läuft also beliebig lange, und eine Anwendung, die selbst langsam liest, wird nicht beendet. Wer einen Stream liest, der absichtlich nur selten wenige Bytes liefert, setzt den Wert auf `0` oder fragt nach Server-Sent Events: Ohne `Accept: text/event-stream` im Request gilt die Grenze auch für eine Antwort, die sich selbst als Event-Stream bezeichnet.
- Bis die Header der Antwort da sind, begrenzt der Read-Timeout alles zusammen: das Finden und Öffnen der Verbindung, das Senden der Entity und die Arbeit des Servers. Für Uploads, die länger dauern, muss er höher sein.
- `sjrws.client.total.timeout` begrenzt zusätzlich die gesamte Dauer. Es ist nicht voreingestellt, weil es auch große Downloads beenden würde.
- Eine Antwort mit mehreren verschiedenen `Content-Length` wird abgelehnt.
- Methode und Header-Namen eines Requests müssen Token nach RFC 9110 sein, Header-Werte dürfen keine Steuerzeichen und keine Zeichen jenseits von ISO-8859-1 enthalten. Der Transport `jdk` nimmt nur ASCII-Zeichen an, `apache` keine von U+0080 bis U+009F. Sonst wird der Request nicht gesendet.
- `Host`, `Connection`, `Content-Length`, `Transfer-Encoding`, `Expect` und `Upgrade` setzt der Client selbst. Werte der Anwendung dafür werden nicht gesendet. Bei `Host`, `Expect` und `Upgrade` steht je einmal eine Warnung im Log.

Eine Response hält ihre Verbindung, bis ihr Body gelesen oder sie geschlossen ist. Deshalb gehört jede Response in ein `try`-with-resources. Vergisst die Anwendung das, räumt der Client die Verbindung auf, sobald der Garbage Collector die Response verworfen hat, spätestens bei `Client.close()`.

Aufrufe nacheinander benutzen dieselbe Verbindung. Dafür muss die Antwort bis zu ihrem Ende gelesen sein, und ein Parser hört nach dem Wert auf, etwa nach der letzten Klammer eines JSON-Dokuments. Der Client liest deshalb nach dem Wert selbst bis zum Ende der Entity, höchstens 8 KiB; kommt mehr, wird die Verbindung wie bisher geschlossen. Wird eine Response ungelesen geschlossen, nimmt er den Rest mit, wenn die Entity eine `Content-Length` bis 8 KiB hat und schon angekommen ist. Er wartet dabei nicht: Was noch unterwegs ist, kostet die Verbindung. Wer nur den Status braucht, liest die Entity trotzdem oder lässt den Server keine senden.

Für das Ende einer Entity wartet der Client auf den Server. Ein Server, der das Ende einer Antwort ohne `Content-Length` getrennt von ihr schreibt und `TCP_NODELAY` nicht setzt, hält es um rund 40 ms zurück; das trifft jeden Client, der eine Antwort ganz liest. Die Server von SJRWS setzen `TCP_NODELAY`.

Für Entities, die als Stream gesendet werden (`InputStream`, `StreamingOutput`, `File`), benutzt der Client eigene virtuelle Threads. Ein mit `executorService(...)` übergebener Executor wird nur für die asynchronen Aufrufe der Anwendung benutzt, er darf also beliebig klein sein.

Schlägt ein Request fehl, sagt die Meldung der `ProcessingException` bei jedem Transport dasselbe: was passiert ist, ob der Request den Server erreicht haben kann und was zu prüfen ist. Die Exception des HTTP-Clients ist die Ursache (`getCause()`). Die Meldungen und was zu tun ist, stehen unter [Betrieb](./operations#meldungen-des-clients).

Ein `SseEventSource` meldet Fehler über `onError`. Bei `503` mit `Retry-After` wartet er so lange wie verlangt, höchstens eine Stunde, und danach wieder mit dem eingestellten Abstand. Eine Zeile `retry` im Stream ändert diesen Abstand, auf mindestens 100 Millisekunden und höchstens eine Stunde. Wird der Client geschlossen, enden seine Quellen. Beim Wiederverbinden sendet er die ID des letzten Events. Eine ID mit einem Steuerzeichen lässt sich nicht senden, mit dem Transport `jdk` auch keine mit Zeichen außerhalb von ASCII, mit `apache` viele davon nicht: Dann verbindet er sich ohne sie und schreibt eine Warnung ins Log, weil Events fehlen können.

### Transporte

Der Client braucht genau wie der Server einen Transport. Jeder ist ein eigenes Bundle:

| Modul | Name | Wann | Weitere Bibliotheken |
|---|---|---|---|
| `client.jdk` | `jdk` | der Normalfall, auch HTTP/2 | keine |
| `client.apache` | `apache` | braucht keinen eigenen Thread, der Aufrufer sendet und liest selbst | Apache HttpClient 5 (in OSGi enthalten) und SLF4J |
| `client.jetty` | `jetty` | Jetty ist schon vorhanden | Jetty Client, in OSGi dazu die Bundles `jetty-compression-common` und `jetty-compression-gzip` |
| `client.netty` | `netty` | Netty ist schon vorhanden | Netty |

Ruft eine Anwendung oft, mit großen Bodys oder auf einem kleinen Gerät auf, nimm `apache`, siehe [die Messungen unter Last](./resources#der-client-unter-last).

Alle außer `jdk` sprechen nur HTTP/1.1. `jdk` spricht HTTP/2 nur mit TLS.

Was ein einzelner Aufruf den Aufrufer kostet, hängt vor allem vom Transport ab: davon, wie oft die Arbeit für einen Aufruf den Thread wechselt. Gemessen am 27.12.2026 auf einem Notebook (Java 25, ein Aufrufer, Aufrufe nacheinander an einen Server auf demselben Gerät, Median aus drei Läufen); die Verhältnisse zählen, nicht die absoluten Werte:

| Transport | Prozessorzeit je `GET` mit kleiner Antwort | je `POST` mit 1 KiB hin und zurück | Median der Dauer (`GET` / `POST`) | Threadwechsel je Aufruf |
|---|---|---|---|---|
| `jdk` | 119 µs | 133 µs | 80 / 94 µs | 9 |
| `apache` | 13 µs | 16 µs | 24 / 34 µs | 1, aus einem virtuellen Thread 4 |
| `jetty` | 84 µs | 101 µs | 68 / 80 µs | 7 |
| `netty` | 40 µs | 41 µs | 56 / 47 µs | 4 bis 6 |
| zum Vergleich `java.net.http.HttpClient` ohne SJRWS | 92 bis 109 µs | 121 bis 123 µs | 74 bis 81 / 88 bis 91 µs | 9 |
| zum Vergleich `HttpURLConnection` ohne SJRWS | 19 µs | 21 µs | 38 / 39 µs | 1 |

Der Aufwand von `jdk` steckt also im HTTP-Client des JDK selbst: Er verteilt jeden Aufruf auf seinen Selektor-Thread und mehrere Aufgaben in weiteren Threads, und SJRWS fügt dem rund ein Zehntel hinzu. Wo viele einzelne Aufrufe nacheinander laufen und die Prozessorzeit zählt, braucht `netty` etwa ein Drittel davon. Bei `apache` erledigt der Thread des Aufrufers den Aufruf selbst, wie bei `HttpURLConnection`: Er schläft je Aufruf einmal, bis die Antwort da ist, und kein anderer Thread muss dafür geweckt werden. Unterbrechen lässt er sich trotzdem, die Verbindung wird dann geschlossen, und das Lesezeitlimit überwacht ein virtueller Thread für alle Aufrufe gemeinsam. Ruft ein virtueller Thread auf, sind es vier Wechsel, weil das JDK dessen Warten auf einen Socket über eigene Threads abwickelt. Aus einem virtuellen Thread kostet ein `GET` deshalb 59 µs. Wo viele einzelne Aufrufe nacheinander laufen, ist `apache` damit der sparsamste Transport, er braucht rund ein Zehntel von `jdk`. Mit 16 gleichzeitigen Aufrufern brauchen `apache` und `netty` 13 und 14 µs je `GET`, `jetty` 23 und `jdk` 29 µs.

Läuft der Aufrufer nicht auf eigenen Kernen, sondern mit einem Prozessorkontingent wie in einem Container (zwei Kerne, Kerne nicht fest zugewiesen, sonst wie oben), dauert jeder Aufruf länger, und die Reihenfolge bleibt: ein `POST` mit 1 KiB kostet mit `apache` 76 µs Prozessorzeit bei 134 µs Dauer, mit `netty` 102 und 122 µs, mit `jetty` 172 und 130 µs, mit `jdk` 319 und 245 µs, mit `HttpURLConnection` 61 und 145 µs.

Mit größeren Entities bleibt die Reihenfolge. Eine Entity, die im Speicher liegt, senden alle Transporte in einem Stück, und eine Antwort mit bekannter Länge bis 256 KiB wird in ein einziges Array gelesen. Gemessen am 27.12.2026 wie oben, ein `POST` mit einem JSON-Dokument hin und zurück:

| Transport | 20 KB: Aufrufe je Sekunde | Prozessorzeit | Allokation | 200 KB: Aufrufe je Sekunde | Prozessorzeit | Allokation |
|---|---:|---:|---:|---:|---:|---:|
| `jdk` | 6.700 | 189 µs | 143 KB | 1.070 | 1.030 µs | 1.211 KB |
| `apache` | 12.500 | 41 µs | 89 KB | 1.740 | 405 µs | 793 KB |
| `jetty` | 6.400 | 147 µs | 91 KB | 1.080 | 799 µs | 799 KB |
| `netty` | 7.100 | 150 µs | 109 KB | 1.160 | 828 µs | 994 KB |
| zum Vergleich `HttpURLConnection` ohne SJRWS | 11.800 | 50 µs | 129 KB | 1.460 | 398 µs | 1.009 KB |

Ruft ein virtueller Thread auf, kostet ein `POST` mit 1 KiB mit `apache` 89 µs Prozessorzeit und mit `HttpURLConnection` 72 µs, die Läufe streuen dabei um ein Drittel. Wer wenige Aufrufe nacheinander absetzt und Prozessorzeit sparen muss, ruft deshalb aus einem Plattform-Thread auf.

Auch wer Server-Sent Events liest, spart mit `apache`: Ein Strom mit 1000 Events kostet den Client 3,1 ms Prozessorzeit, mit `jdk` 11,4 ms.

Die Transporte unterscheiden sich, wenn ein fremder Server einen Upload früh ablehnt und die Verbindung zurücksetzt: `apache` und `netty` liefern den Status der Antwort trotzdem, `jdk` und `jetty` melden dann oft nur einen I/O-Fehler, weil ihre Bibliotheken die Antwort verwerfen, sobald das Senden scheitert. Gegen Server von SJRWS tritt das innerhalb der Grenzen oben nicht auf. Wo große Uploads an fremde Server gehen und der Status wichtig ist, ist `apache` oder `netty` die bessere Wahl.

Liefert die Anwendung eine Entity als Stream und kommt diese nicht, beendet das Lesezeitlimit den Aufruf bei `apache` und `jetty`. `jdk` und `netty` lesen die Entity im Thread des Aufrufers und warten, bis sie kommt oder der Aufrufer unterbrochen wird.

Schickt ein Server nach seiner Antwort weitere Daten, schließen alle Transporte die Verbindung, statt die Daten für die nächste Antwort zu halten. `apache` bemerkt das bei TLS nur, wenn die Daten zusammen mit der Antwort angekommen sind.

- Ist nur ein Transport da, wird er benutzt. Bei mehreren gilt `jdk`, wenn nichts anderes eingestellt ist.
- Fehlt der eingestellte Transport, funktioniert der Client nicht, und die Meldung nennt die vorhandenen. Er weicht nicht stillschweigend auf einen anderen aus.

## Komponenten und PIDs

SJRWS besteht in OSGi aus Komponenten für Declarative Services. Der Name einer Komponente ist ihr Klassenname, damit findet man sie mit `scr:info`.

| Komponente | Bundle | PID | Konfiguration | Braucht |
|---|---|---|---|---|
| `org.gecko.sjrws.whiteboard.Whiteboard` | `whiteboard` | `org.gecko.sjrws.whiteboard` | Pflicht (`REQUIRE`), darf leer sein | einen `ServerTransport`, den `RuntimeDelegate` aus `common` |
| `org.gecko.sjrws.client.osgi.ClientConfiguration` | `client` | Factory-PID `org.gecko.sjrws.client` | Pflicht (`REQUIRE`), je Konfiguration ein Client | `ClientWhiteboard` |
| `org.gecko.sjrws.client.osgi.ClientWhiteboard` | `client` | keine | keine | den `RuntimeDelegate`. Registriert `ClientBuilder`, `Client` und `JakartarsClientRuntime` |
| `org.gecko.sjrws.server.servlet.WhiteboardTransports` | `server.servlet` | keine | keine | mindestens einen `HttpServiceRuntime` |
| die Transporte in `server.jdk`, `server.jetty`, `server.netty`, `client.jdk`, `client.apache`, `client.jetty`, `client.netty` | | keine | keine | |
| die Features in `json.b`, `json.nano` und `inject` | | keine | keine | |

Warum die Konfiguration Pflicht ist: So öffnet sich kein Port ungefragt, und der Server startet nicht erst mit Standardwerten und dann noch einmal mit den richtigen.

## Service Properties

Was SJRWS an Services liest:

| Eigenschaft | An | Bedeutung |
|---|---|---|
| `osgi.jakartars.resource`, `osgi.jakartars.extension`, `osgi.jakartars.application.base` | Services der Anwendung | machen einen Service zur Resource, Extension oder Anwendung (Kapitel 151) |
| `osgi.jakartars.name`, `osgi.jakartars.application.select`, `osgi.jakartars.extension.select`, `osgi.jakartars.whiteboard.target` | Services der Anwendung | Name und Auswahl nach Kapitel 151, siehe [Whiteboard](./osgi) |
| `osgi.jakartars.client.select` | Extensions | Filter für die Clients, an die die Extension gebunden wird, siehe [Clients](./osgi-client) |
| `service.ranking` | alle | entscheidet bei gleichem Namen, bei mehreren `ServerTransport` und bei der Reihenfolge |
| `service.scope` | Resources und Extensions | `prototype`: eine Instanz je Request |
| `osgi.http.endpoint` | `HttpServiceRuntime` | Adressen des Servlet-Containers. Daraus entsteht `osgi.jakartars.endpoint`. Hat kein ausgewählter `HttpServiceRuntime` eine Adresse mit `://`, ist `osgi.jakartars.endpoint` leer, die Anwendungen werden trotzdem bedient |
| alle Eigenschaften | `HttpServiceRuntime` | der Filter in `osgi.http.whiteboard.target` der Konfiguration wird mit ihnen verglichen, zum Beispiel `(id=demowb)` |

Was SJRWS veröffentlicht:

| Eigenschaft | An | Wert |
|---|---|---|
| `osgi.jakartars.endpoint` | `JakartarsServiceRuntime` | `String[]` mit den Adressen des Whiteboards samt `sjrws.context.path`, jede endet mit `/`. Mit `sjrws.host=0.0.0.0` stehen dort `localhost` und alle Adressen des Rechners außer Loopback und Link-Local |
| `service.changecount` | `JakartarsServiceRuntime`, `JakartarsClientRuntime` | steigt mit jeder Änderung des DTO |
| Eigenschaften der Konfiguration ohne `sjrws.` | `JakartarsServiceRuntime` | unverändert, siehe [Mit OSGi](#mit-osgi) |
| `osgi.jakartars.client.name` | `Client`, `ClientBuilder` | Name des Clients, `.default` für den Standard-Client |
| `osgi.jakartars.client.factorypid` | `ClientBuilder` des Standard-Clients | `org.gecko.sjrws.client` |
| `osgi.jakartars.name` | Features der Bundles `json.b`, `json.nano`, `inject` | `sjrws.json.b`, `sjrws.json.nano`, `sjrws.inject`. Sie gelten für alle Anwendungen, die JSON-Features auch für alle Clients, mit `service.ranking` `-1000`. Eine eigene Extension mit höherem Ranking hat damit Vorrang |
| `sjrws.servlet.runtimes.changecount` | `ServerTransport` von `server.servlet` | steigt, wenn ein `HttpServiceRuntime` kommt, geht oder seine Eigenschaften ändert. Das Whiteboard prüft dann, ob sich seine Adressen geändert haben |
| `osgi.http.whiteboard.servlet.pattern`, `.servlet.name`, `.servlet.asyncSupported`, `.context.name`, `.context.path`, `.context.select` | Servlets und Kontexte von `server.servlet` | Muster `/*`, Namen der Form `sjrws.<Bundle-ID>.<Nummer>`, dazu die `osgi.http.whiteboard.*` aus der Konfiguration |

In der Konfiguration einer Anwendung steht unter `osgi.jakartars.application.serviceProperties` die Map mit den Service Properties ihres Service, wie es Kapitel 151 verlangt.

Ohne OSGi lädt SJRWS `Feature` und `DynamicFeature` (Server) und `Feature` (Client) über den `ServiceLoader`. Die Eigenschaft `jakarta.ws.rs.loadServices=false` in `Application.getProperties()` oder am `ClientBuilder` schaltet das ab.

## Einstellungen des JDK-Servers

Der Server des JDK kennt einige Grenzen nur als System Property und liest sie einmal je Prozess. `server.jdk` setzt sie aus der ersten Konfiguration, wenn sie noch nicht gesetzt sind:

| Eigenschaft | System Property des JDK |
|---|---|
| `sjrws.request.timeout` | `sun.net.httpserver.maxReqTime` |
| `sjrws.idle.timeout` | `sun.net.httpserver.idleInterval` |
| `sjrws.max.connections` | `jdk.httpserver.maxConnections` und `sun.net.httpserver.maxIdleConnections` |
| `sjrws.max.header.size` | `sun.net.httpserver.maxReqHeaderSize` |
| keine, immer `true` | `sun.net.httpserver.nodelay` |

- Ein zweiter Server im selben Prozess und jede spätere Änderung der Konfiguration laufen mit den Werten des ersten. Weicht ein Wert ab, steht beim Start eine Warnung im Log, die ihn und die System Property nennt. Abhilfe: die System Properties beim Start der JVM setzen. Wer mehrere Server mit verschiedenen Grenzen in einem Prozess braucht, nimmt Jetty oder Netty.
- Hat etwas anderes im Prozess den Server des JDK schon vor SJRWS benutzt, zum Beispiel ein Java-Agent für Metriken, kommen die Grenzen zu spät und wirken nicht. `server.jdk` prüft das beim Start mit einem Request an sich selbst über die Loopback-Schnittstelle und schreibt eine Warnung mit den nötigen System Properties ins Log. Bis dahin überwacht es die Zeit für den Body eines Requests selbst, langsame Header und die Zahl der Verbindungen sind aber nicht begrenzt.
- Die Properties bleiben nach dem Stoppen gesetzt, weil das JDK sie nicht noch einmal liest. So erfährt der nächste Server, was wirklich gilt.
- `sun.net.httpserver.nodelay` sendet kleine Antworten sofort, statt auf weitere Daten zu warten. Ein Wert, der beim Start der JVM gesetzt ist, bleibt.
- `sun.net.httpserver.maxIdleConnections` ist die Zahl der Verbindungen, die zwischen zwei Requests offen bleiben dürfen. Das JDK erlaubt von sich aus 200 und schließt jede weitere nach ihrer Antwort, ohne es dem Client mit `Connection: close` zu sagen: Dessen nächster Request auf dieser Verbindung scheitert. `server.jdk` setzt sie deshalb auf den Wert von `sjrws.max.connections`.
- Die Zahl der Header begrenzt das JDK selbst (`sun.net.httpserver.maxReqHeaders`), von sich aus auf 200. `server.jdk` setzt sie auf 210, um zu merken, ob seine Grenzen wirken. Dafür gibt es keine Einstellung in SJRWS, auf den anderen Transporten begrenzt allein `sjrws.max.header.size`.
- Die Zeit für einen Client, der die Antwort nicht abnimmt, überwacht `server.jdk` selbst. Sie gilt je Server.

Temporäre Dateien für Parameter vom Typ `File` oder `Path` liegen im Verzeichnis der System Property `java.io.tmpdir`, siehe [Sicherheit](./security).
