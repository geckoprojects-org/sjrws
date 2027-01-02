# Threads und Grenzen

Diese Seite nennt die Threads von SJRWS: wer sie startet, wann sie enden, wo man einen eigenen Executor mitgeben kann und welche Einstellung was begrenzt. Die Namen sind die, die man in einem Thread-Dump sieht.

## Kurz gesagt

- **Jeder Request hat seinen eigenen virtuellen Thread.** Er entsteht mit dem Request und endet mit ihm. Es gibt keinen Pool und damit auch keine Poolgröße einzustellen.
- **Begrenzt wird die Zahl der Requests, nicht die der Threads.** `sjrws.max.requests` ist die wichtigste Einstellung.
- **Plattform-Threads sind wenige und bleiben gleich viele.** Ihre Zahl wächst nicht mit der Last: Der Webserver hat einen bis drei, und die JVM hat je Prozessor einen dazu, um die virtuellen Threads auszuführen.
- **Einen `ExecutorService` kann man dem Client mitgeben**, für die asynchronen Aufrufe der Anwendung. Am Server gibt es keinen.

## Server

### Threads für Requests

```mermaid
flowchart LR
    net["Verbindungen"] --> io["Thread des Webservers<br/>(Plattform)"]
    io -->|"einer je Request"| v1["sjrws-0<br/>(virtuell)"]
    io --> v2["sjrws-1<br/>(virtuell)"]
    io --> v3["sjrws-2<br/>(virtuell)"]
    v1 --> lim["RequestLimiter<br/>sjrws.max.requests"]
    v2 --> lim
    v3 --> lim
    lim --> app["Filter, Resource-Methode,<br/>Antwort"]
```

Der virtuelle Thread macht alles: Er liest den Body, führt Filter und Resource-Methode aus und schreibt die Antwort. Wartet er, zum Beispiel auf eine Datenbank, belegt er keinen Plattform-Thread. Die JVM führt virtuelle Threads auf Träger-Threads aus (`ForkJoinPool-1-worker-…`), normalerweise so vielen, wie es Prozessoren gibt. Das ist Sache der JVM und nicht von SJRWS, die Systemeigenschaft heißt `jdk.virtualThreadScheduler.parallelism`.

In einem Servlet-Container (`server.servlet`) entscheidet der Container, welcher Thread einen Request bearbeitet. SJRWS startet dafür keinen.

### Plattform-Threads je Transport

| Transport | Thread | Wozu |
|---|---|---|
| `server.jdk` | `HTTP-Dispatcher` | nimmt Verbindungen an und wartet auf Requests |
| | `idle-timeout-task`, `req-rsp-timeout-task` | Timer des JDK für unbenutzte Verbindungen und für `sjrws.request.timeout` |
| `server.jetty` | `Scheduler-…` | Zeitlimits von Jetty |
| | `jetty-virtual-thread-pool-keepalive` | gehört zum Thread-Pool von Jetty |
| `server.netty` | `sjrws-netty-…` | die beiden I/O-Threads, oder so viele, wie `sjrws.netty.threads` angibt |
| `server.servlet` | keine | der Container hat eigene |

Sie werden mit dem Server gestartet und enden mit `stop()`.

### Virtuelle Threads für andere Arbeit

| Thread | Wer startet ihn | Wie lange |
|---|---|---|
| `sjrws-watchdog` | `server.jdk` und `server.jetty`, einer je Server | solange der Server läuft. Beendet, was ein Client zu lange aufhält |
| Thread des `UpdateWorker` | das Whiteboard | nur während einer Aktualisierung nach einer Änderung der Services |
| `sjrws-whiteboard-retry` | das Whiteboard | nur wenn der Server nicht starten konnte, bis zum nächsten Versuch |

### Requests, die ohne Thread warten

Eine Methode mit `@Suspended AsyncResponse` oder `CompletionStage` und ein Event-Stream geben ihren Thread zurück, sobald die Methode zurückkehrt. Die Antwort schreibt später der Thread, der `resume` aufruft oder das Ergebnis liefert. **Welcher das ist, entscheidet die Anwendung**, und hier ist auch der Platz für einen eigenen Executor:

```java
@GET
public CompletionStage<Report> report() {
	return CompletableFuture.supplyAsync(this::compute, executor);
}
```

Das gemeinsame Zeitlimit `sjrws.suspend.timeout` braucht keinen eigenen Thread. Alle Requests warten gleich lange, also läuft immer der älteste zuerst ab, und ein Timer für diesen genügt.

### Hält der Server die JVM am Leben?

Nein. `SeBootstrap` startet den Server in einem virtuellen Thread, deshalb sind alle seine Threads Daemons. Ein Programm, dessen `main`-Methode nach dem Start zurückkehrt, endet sofort und der Server mit ihm. Der Hauptthread muss also warten:

```java
SeBootstrap.start(App.class).toCompletableFuture().join();
Thread.currentThread().join();
```

In OSGi hält das Framework die JVM am Leben.

## Client

| Thread | Wer startet ihn | Wozu |
|---|---|---|
| der Thread des Aufrufers | die Anwendung | synchrone Aufrufe laufen dort, Filter und das Lesen der Entity eingeschlossen |
| `sjrws-client-…` (virtuell) | der Client, einer je Aufgabe | asynchrone Aufrufe ohne eigenen Executor, Entities, die als Stream gesendet werden, interne Arbeit |
| `sjrws-client-timeouts` (virtuell) | der Client | nur solange es Antworten zu überwachen gibt |
| `sjrws-sse` (virtuell) | `SseEventSource` | von `open()` bis `close()`, einer je Quelle |
| `sjrws-client-retire` (virtuell) | der Client | nur wenn ein ersetzter Client noch laufende Aufrufe hat, höchstens `sjrws.client.shutdown.timeout` |

Dazu kommen die Threads des HTTP-Clients. Sie entstehen mit dem ersten Request und enden, wenn der Client geschlossen wird:

| Transport | Plattform-Threads | Weitere virtuelle Threads |
|---|---|---|
| `client.jdk` | `HttpClient-…-SelectorManager` | |
| `client.apache` | keine, der Aufrufer sendet und liest selbst | `sjrws-client-apache-timeouts`, während Requests laufen, `sjrws-client-apache-lookup`, während ein Name aufgelöst wird, `sjrws-client-apache-idle`, solange es Verbindungen gibt |
| `client.jetty` | `sjrws-client-jetty-scheduler-…`, `jetty-virtual-thread-pool-keepalive` | für die Ereignisse der Verbindungen |
| `client.netty` | `sjrws-client-netty-…`, einer für alle Verbindungen | `sjrws-client-netty-lookup`, während ein Name aufgelöst wird |

Die beiden Threads von `client.jetty` sind keine Daemons, wenn der erste Request aus einem gewöhnlichen Thread kommt: Ein Client, der nicht geschlossen wird, hält dann die JVM am Leben.

## Einen Executor mitgeben

| Wo | Was er ausführt | Was er nicht ausführt |
|---|---|---|
| `ClientBuilder.executorService(...)` | die asynchronen Aufrufe der Anwendung: `async()`, `rx()`, `submit()`, eine Aufgabe je Aufruf | die interne Arbeit des Clients. Er darf deshalb klein sein, selbst ein einziger Thread blockiert den Client nicht |
| `ClientBuilder.scheduledExecutorService(...)` | nichts: Er wird angenommen, weil die API ihn vorsieht. Gewartet wird in virtuellen Threads | |
| Ergebnis einer Resource-Methode (`CompletionStage`, `AsyncResponse`) | was die Anwendung ihm gibt | den Empfang des Requests und die Filter vor der Methode |
| Server | lässt sich nicht mitgeben. Die Last begrenzt `sjrws.max.requests` | |

Einen mitgegebenen Executor beendet SJRWS nie. Ohne eigenen läuft jeder asynchrone Aufruf in einem virtuellen Thread, ohne Grenze. Werden viele Aufrufe gleichzeitig gestartet und soll die Gegenseite geschont werden, gibt man einen Executor mit fester Anzahl Threads mit.

## Ressourcen einschränken oder mehr erlauben

### Server

| Einstellung | Standard | Was sie begrenzt | Senken | Erhöhen |
|---|---|---|---|---|
| `sjrws.max.requests` | `64` | Requests, die gleichzeitig bearbeitet werden, und damit virtuelle Threads, Bodys und Ergebnisse im Heap | weniger Speicher, Clients bekommen früher 503 | mehr Requests, die auf etwas anderes warten, zum Beispiel eine Datenbank |
| `sjrws.application.max.requests` | keine | dasselbe für eine einzelne Anwendung | eine langsame Anwendung lässt den anderen Platz | |
| `sjrws.max.suspended` | `64` | Requests, die ohne Thread warten, und Event-Streams zusammen | weniger offene Verbindungen | viele Event-Streams oder Long Polling. Dann auch `sjrws.max.connections` erhöhen |
| `sjrws.max.connections` | `256` | offene Verbindungen, also Sockets und ihre Puffer | weniger Speicher für Puffer | viele Clients, die ihre Verbindung behalten |
| `sjrws.max.entity.size` | 1 MiB | den größten Body und damit den Speicher je Request | weniger Speicher | Uploads. Diese als `InputStream` lesen |
| `sjrws.netty.threads` | `2`, bei einem Prozessor `1` | I/O-Threads von `server.netty` | ein Plattform-Thread weniger | wenn diese Threads ihre Prozessoren ganz auslasten |
| `sjrws.request.timeout`, `sjrws.idle.timeout`, `sjrws.suspend.timeout` | 30 s, 30 s, 60 s | wie lange ein Client einen dieser Plätze belegen kann | Plätze werden früher frei | langsame Leitungen, Long Polling |

Die größte Zahl virtueller Threads für Requests ist `sjrws.max.requests` plus die, die gerade abgelehnt werden: Ein Request über der Grenze wartet bis zu eine Sekunde auf einen Platz und bekommt dann 503 mit `Retry-After: 1`. Im Heap sind höchstens etwa `sjrws.max.requests` × `sjrws.max.entity.size` Bytes an Request-Bodys.

Lange Rechenarbeit ist kein Grund für eine höhere Grenze: Sie braucht Prozessoren, und mehr Requests gleichzeitig machen dann nur jeden einzelnen langsamer.

### Client

| Einstellung | Standard | Was sie begrenzt |
|---|---|---|
| `sjrws.client.max.entity.size` | 8 MiB | was je Antwort im Speicher gesammelt wird |
| `sjrws.client.connect.timeout`, `sjrws.client.read.timeout` | 10 s, 30 s | wie lange ein Aufruf seinen Thread belegt, wenn der Server schweigt |
| `sjrws.client.total.timeout` | keine | den ganzen Aufruf |
| `sjrws.client.min.data.rate` | 256 Byte/s | Server, die sehr langsam senden |
| eigener Executor | keiner | gleichzeitige asynchrone Aufrufe |

Für Verbindungen hat der Client keine Grenze. Es sind so viele offen, wie Aufrufe gleichzeitig laufen.

Eine Antwort, die die Anwendung als Strom liest, wird dem Leser nur bis zu einer Grenze voraus empfangen. Ein langsamer Leser bremst also den Server, statt den Speicher zu füllen. Bei `client.netty` sind das 64 KB und dazu ein Lesevorgang von höchstens 64 KB.

Alle Einstellungen mit ihren Wertebereichen stehen unter [Konfiguration](./configuration), empfohlene Werte für einen Raspberry Pi unter [Ressourcenverbrauch](./resources#einstellungen-fur-kleine-gerate).
