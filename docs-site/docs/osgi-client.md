# Clients und Client-Bindung

Extensions sind in OSGi Services. Das Whiteboard der Spezifikation bindet sie nur an Anwendungen auf dem Server. SJRWS erweitert das auf Clients: Ein Message Body Reader wird einmal registriert und steht Server und Client zur Verfügung.

## Einen Client holen

Der Standard-Client `.default` ist immer da:

```java
@Reference
private ClientBuilder builder;   // Prototype, jeder bekommt einen eigenen

@Reference
private Client client;           // fertig gebaut, teilt sich die Verbindungen
```

Weitere Clients entstehen durch Konfiguration. Jede Konfiguration der Factory-PID `org.eclipse.osgitech.sjrws.client` ist ein Client, der Teil nach `~` ist sein Name:

```json
{
  "org.eclipse.osgitech.sjrws.client~broker": {
    "sjrws.client.read.timeout:Integer": 5000,
    "sjrws.client.tls.truststore": "/etc/sjrws/broker.p12",
    "osgi.jakartars.extension.select": ["(osgi.jakartars.name=codec)"]
  }
}
```

```java
@Reference(target = "(osgi.jakartars.name=broker)")
private Client client;
```

Es gelten alle [Einstellungen des Clients](./konfiguration#client). Der Standard-Client ist mit Absicht nicht konfigurierbar. Sonst müsste er beim Start erst ohne und dann mit Konfiguration registriert werden, und alle Komponenten, die ihn benutzen, würden zweimal aktiviert.

## Extensions binden

Es gibt zwei Wege, sie lassen sich kombinieren.

**Die Extension wählt ihre Clients** mit `osgi.jakartars.client.select`, einem Filter auf die Eigenschaften der Clients:

```java
@Component
@JakartarsExtension
@JakartarsName("codec")
@JakartarsClientSelect("(osgi.jakartars.name=broker)")
@Consumes("application/json")
public class Codec implements MessageBodyReader<Model> { … }
```

| Eigenschaften der Extension | Wirkt auf |
|---|---|
| nur `osgi.jakartars.extension=true` | Anwendungen |
| nur `osgi.jakartars.client.select` | Clients |
| beide | Anwendungen und Clients |

**Der Client verlangt Extensions** mit `osgi.jakartars.extension.select`. Das funktioniert auch mit vorhandenen Extensions, die von der Client-Bindung nichts wissen. Solange eine verlangte Extension fehlt, gibt es den Service nicht. Eine Komponente mit einer Referenz darauf startet also erst, wenn der Client vollständig ist.

## Was bei Änderungen passiert

- Kommt oder geht eine Extension, bekommen auch bereits gebaute Clients den neuen Satz, und zwar auf einmal.
- Fehlt eine verlangte Extension, werfen bereits gebaute Clients eine `IllegalStateException`. Sie arbeiten nie ohne sie weiter.
- Laufende Aufrufe werden mit den Extensions beendet, mit denen sie begonnen haben.
