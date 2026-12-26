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
| `sjrws.max.connections` | `256` | offene Verbindungen |
| `sjrws.request.timeout` | `30` | Sekunden, bis ein Request ganz empfangen sein muss |
| `sjrws.idle.timeout` | `30` | Sekunden, die eine unbenutzte Verbindung offen bleibt |
| `sjrws.shutdown.timeout` | `5` | Sekunden, die laufende Requests beim Stoppen noch bekommen |
| `sjrws.security.headers` | `true` | setzt die Header aus [Sicherheit](./sicherheit) |
| `sjrws.session.shared` | `false` | nur im Servlet Whiteboard: alle Anwendungen teilen sich die [Sessions](./osgi#sessions) |
| `sjrws.tls.*` | aus | siehe [TLS](./tls) |

::: warning Nur vom selben Rechner erreichbar
In der Voreinstellung lauscht der Server auf `localhost`. **In einem Container ist er damit von außen nicht erreichbar**, auch wenn der Port freigegeben ist. Für Zugriffe aus dem Netz setzt man `sjrws.host=0.0.0.0`. Beim Start steht im Log, wenn der Server nur lokal erreichbar ist.
:::

Lauscht der Server nur auf Loopback, sind im `Host`-Header nur `localhost`, `127.0.0.1` und `[::1]` erlaubt. Das schützt vor DNS-Rebinding. Ein Request mit einem anderen Namen bekommt 421. Steht ein Reverse Proxy auf demselben Rechner davor, gehört der öffentliche Name in `sjrws.allowed.hosts`.

In einem Servlet-Container entscheidet der Container über Adresse, Verbindungen und TLS. Der `Host`-Header wird dort nur geprüft, wenn `sjrws.allowed.hosts` gesetzt ist.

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
| `sjrws.client.read.timeout` | `30000` | Millisekunden bis zu den Headern der Antwort |
| `sjrws.client.proxy` | keiner | `host:port` |
| `sjrws.client.transport` | siehe unten | `jdk`, `apache`, `jetty` oder `netty` |
| `sjrws.client.shutdown.timeout` | `5` | Sekunden, nur in OSGi: so lange wartet das Abmelden einer Extension auf laufende Aufrufe |
| `sjrws.client.tls.*` | JDK | siehe [TLS](./tls) |

```java
Client client = ClientBuilder.newBuilder()
		.connectTimeout(2, TimeUnit.SECONDS)
		.property("sjrws.client.proxy", "proxy.example.com:3128")
		.build();
```

Werte aus den Methoden des Builders haben Vorrang. Der Client folgt keinen Redirects und speichert keine Cookies.

### Transporte

Der Client braucht genau wie der Server einen Transport. Jeder ist ein eigenes Bundle:

| Modul | Name | Wann | Weitere Bibliotheken |
|---|---|---|---|
| `client.jdk` | `jdk` | der Normalfall, auch HTTP/2 | keine |
| `client.apache` | `apache` | braucht keinen eigenen I/O-Thread | Apache HttpClient 5 (in OSGi enthalten) und SLF4J |
| `client.jetty` | `jetty` | Jetty ist schon vorhanden | Jetty Client |
| `client.netty` | `netty` | Netty ist schon vorhanden | Netty |

Alle außer `jdk` sprechen nur HTTP/1.1.

- Ist nur ein Transport da, wird er benutzt. Bei mehreren gilt `jdk`, wenn nichts anderes eingestellt ist.
- Fehlt der eingestellte Transport, funktioniert der Client nicht, und die Meldung nennt die vorhandenen. Er weicht nicht stillschweigend auf einen anderen aus.

## Einstellungen des JDK-Servers

Der Server des JDK kennt einige Grenzen nur als System Property und liest sie einmal je Prozess. `server.jdk` setzt sie aus der ersten Konfiguration, wenn sie noch nicht gesetzt sind. Wer mehrere Server mit verschiedenen Grenzen in einem Prozess braucht, nimmt Jetty oder Netty.
