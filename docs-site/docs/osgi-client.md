# Clients und Client-Bindung

Extensions sind in OSGi Services. Das Whiteboard der Spezifikation bindet sie nur an Anwendungen auf dem Server. SJRWS erweitert das auf Clients: Ein Message Body Reader wird einmal registriert und steht Server und Client zur Verfügung.

::: info Stand der Spezifikation
Namen und Verhalten folgen dem Entwurf für konfigurierbare Clients in [osgi/osgi#607](https://github.com/osgi/osgi/issues/607). Er ist noch nicht veröffentlicht und kann sich ändern. `osgi.jakartars.client.select` ist unsere Ergänzung.
:::

## Einen Client holen

Der Standard-Client `.default` ist da, sobald ein [Transport](./konfiguration#transporte) installiert ist:

```java
@Reference
private ClientBuilder builder;   // Prototype, jeder bekommt einen eigenen

@Reference
private Client client;           // fertig gebaut, teilt sich die Verbindungen
```

Weitere Clients entstehen durch Konfiguration. Jede Konfiguration der Factory-PID `org.eclipse.osgitech.sjrws.client` ist ein Client, sein Name steht in `name`. Ohne `name` gilt der Teil nach `~`:

```json
{
  "org.eclipse.osgitech.sjrws.client~broker": {
    "sjrws.client.read.timeout:Integer": 5000,
    "sjrws.client.tls.truststore": "/etc/sjrws/broker.p12",
    "extension.filters": ["(osgi.jakartars.name=codec)"]
  }
}
```

```java
@Reference(target = "(osgi.jakartars.client.name=broker)")
private Client client;
```

Die Factory-PID steht auch am Service `ClientBuilder` des Standard-Clients, in `osgi.jakartars.client.factorypid`.

Es gelten alle [Einstellungen des Clients](./konfiguration#client). Der Standard-Client ist mit Absicht nicht konfigurierbar. Sonst müsste er beim Start erst ohne und dann mit Konfiguration registriert werden, und alle Komponenten, die ihn benutzen, würden zweimal aktiviert.

## Extensions binden

Es gibt zwei Wege, sie lassen sich kombinieren.

**Die Extension wählt ihre Clients** mit `osgi.jakartars.client.select`, einem oder mehreren Filtern auf die Eigenschaften der Clients. Einer davon muss passen:

```java
@Component
@JakartarsExtension
@JakartarsName("codec")
@JakartarsClientSelect("(osgi.jakartars.client.name=broker)")
@Consumes("application/json")
public class Codec implements MessageBodyReader<Model> { … }
```

| Eigenschaften der Extension | Wirkt auf |
|---|---|
| nur `osgi.jakartars.extension=true` | Anwendungen |
| nur `osgi.jakartars.client.select` | Clients |
| beide | Anwendungen und Clients |

**Der Client verlangt Extensions** mit `extension.filters`. Das funktioniert auch mit vorhandenen Extensions, die von der Client-Bindung nichts wissen. Solange eine verlangte Extension fehlt, gibt es den Service nicht. Eine Komponente mit einer Referenz darauf startet also erst, wenn der Client vollständig ist.

## Was bei Änderungen passiert

- Kommt oder geht eine Extension, bekommen auch bereits gebaute Clients den neuen Satz, und zwar auf einmal.
- Fehlt eine verlangte Extension, werfen bereits gebaute Clients eine `IllegalStateException`. Sie arbeiten nie ohne sie weiter.
- Laufende Aufrufe werden mit den Extensions beendet, mit denen sie begonnen haben. Ein Aufruf läuft, bis der Body der Antwort gelesen oder die `Response` geschlossen ist. Auch `readEntity` nach `get()` benutzt also noch den Reader, den es beim Senden gab. Ausgenommen sind Event-Streams und Antworten, die mit `bufferEntity()` gepuffert wurden: Sie werden mit den Extensions gelesen, die es beim Lesen gibt.
- Das Abmelden einer Extension wartet auf laufende Aufrufe, je Client höchstens `sjrws.client.shutdown.timeout` Sekunden.
- Ändert sich die Konfiguration eines Clients oder wird er entfernt, werden laufende Aufrufe noch beendet. Seine Verbindungen werden danach geschlossen, spätestens nach `sjrws.client.shutdown.timeout` Sekunden. Neue Aufrufe über den alten Service werfen eine `IllegalStateException`.

## Fehler finden

Der Service `JakartarsClientRuntime` liefert den Zustand aller Clients als DTO, `service.changecount` ändert sich mit ihm:

```java
for (FailedClientDTO failed : runtime.getRuntimeDTO().failedClientDTOs) {
	System.out.println(failed.name + ": " + failed.message);
}
```

`unsatisfiedFilters` nennt die Filter, zu denen eine Extension fehlt. `failedExtensionDTOs` enthält Extensions, die einen Client auswählen und nicht benutzt werden. Alles steht auch im Log, siehe [Fehler finden](./fehler).

Eine defekte Extension, die den Client nur mit `osgi.jakartars.client.select` auswählt, wird gemeldet, und der Client arbeitet ohne sie. **Was für die Sicherheit nötig ist, zum Beispiel eine Anmeldung, gehört deshalb in `extension.filters`.**
