# Umstieg vom Jersey-Whiteboard

SJRWS ersetzt `org.eclipse.osgitech.rest` samt Jersey und HK2. Resources, Extensions und Anwendungen nach Kapitel 151 bleiben, wie sie sind. Zu ändern sind die Bundles und die Konfiguration.

## Bundles

| Bisher | Mit SJRWS |
|---|---|
| `org.eclipse.osgitech.rest`, `org.glassfish.jersey.*`, `org.glassfish.hk2.*`, `javassist`, `aopalliance-repackaged` | `common`, `server`, `client`, `whiteboard` |
| `org.eclipse.osgitech.rest.jetty` | `server.jdk`, `server.jetty` oder `server.netty` |
| `org.eclipse.osgitech.rest.servlet.whiteboard` | `server.servlet` |
| `org.eclipse.osgitech.rest.sse` | im Kern enthalten |
| `jersey-media-json-binding`, `jersey-media-json-jackson` | `json.b`, `json.nano` oder die Provider von Jackson |
| `org.eclipse.fennec.codec.rest` | [`codec`](./json#emf) |
| `jakarta.ws.rs-api` 3.1 | `jakarta.ws.rs-api` 4.0 |
| `org.osgi.service.jakartars` 2.0.0 | **entfernen**, siehe unten |

- **Das API-Bundle `org.osgi.service.jakartars` 2.0.0 muss entfernt werden.** Die Pakete `org.osgi.service.jakartars.runtime`, `.runtime.dto`, `.whiteboard`, `.whiteboard.annotations` und `.whiteboard.propertytypes` exportiert `whiteboard` selbst, `org.osgi.service.jakartars.client` exportiert `client`. Das veröffentlichte Bundle lässt sich mit Jakarta REST 4 nicht auflösen. Zum Kompilieren bleibt es als Abhängigkeit brauchbar.
- Bundles, die `jakarta.ws.rs` nur bis Version 4 importieren (`[3.1,4)`), müssen neu gebaut werden. Die Bundles von SJRWS importieren `[4.0,6)`.
- Welche Bundles jede Variante genau braucht, steht unter [Betrieb](./betrieb#varianten).

## Konfiguration

Die alten PIDs haben keine Wirkung, und keine `jersey.*`-Eigenschaft wird ausgewertet. SJRWS kennt eine PID für alle Transporte: `org.eclipse.osgitech.sjrws.whiteboard`. Ohne Konfiguration startet der Server nicht, sie darf aber leer sein. Alle neuen Einstellungen mit Standardwert und Grund stehen unter [Konfiguration](./konfiguration).

| Bisher | Mit SJRWS |
|---|---|
| PID `JakartarsWhiteboardComponent` (eigener Jetty, Bundle `org.eclipse.osgitech.rest.jetty`) | PID `org.eclipse.osgitech.sjrws.whiteboard` mit `server.jdk`, `server.jetty` oder `server.netty` |
| Factory-PID `JakartarsServletWhiteboardRuntimeComponent`, zum Beispiel `JakartarsServletWhiteboardRuntimeComponent~demo` (Bundle `org.eclipse.osgitech.rest.servlet.whiteboard`) | dieselbe PID `org.eclipse.osgitech.sjrws.whiteboard` mit `server.servlet` |
| Condition `osgi.condition.id=jersey.runtime` | entfällt. Referenzen darauf entfernen |

### Eigener Server

| `JakartarsWhiteboardComponent` | Vorgabe | SJRWS | Vorgabe |
|---|---|---|---|
| `jersey.schema` | `http` | entfällt, `https` folgt aus `sjrws.tls.*` | |
| `jersey.host` | `localhost` | `sjrws.host` | `localhost` |
| `jersey.port` | `8181` | `sjrws.port` | `8080` |
| `jersey.context.path` | `/rest` | `sjrws.context.path` | **leer** |
| `jersey.jakartars.whiteboard.name` | `Jersey REST` | entfällt, siehe unten | |
| `jersey.disable.sessions` | `true` | entfällt, eigene Server haben keine Sessions | |

### Servlet Whiteboard

| `JakartarsServletWhiteboardRuntimeComponent` | Vorgabe | SJRWS | Vorgabe |
|---|---|---|---|
| `jersey.context.path` | `/` | `sjrws.context.path` | leer |
| `jersey.jakartars.whiteboard.name` | `Jersey REST` | entfällt, siehe unten | |
| `osgi.http.whiteboard.target` | keine | gleicher Name | keine |

Adresse und Port gehören wie bisher dem Servlet-Container, zum Beispiel `org.osgi.service.http.port` von Apache Felix HTTP. `sjrws.host` und `sjrws.port` haben im Servlet Whiteboard keine Wirkung. `sjrws.tls.*` darf dort nicht gesetzt sein, sonst startet das Whiteboard nicht: TLS und Client-Zertifikate bleiben Sache des Containers, zum Beispiel `org.apache.felix.https.*`.

- Bisher entstand je Konfiguration der Factory und je passendem `HttpServiceRuntime` ein REST Whiteboard. SJRWS hat eine Konfiguration und ein Whiteboard. Bei mehreren Servlet Whiteboards wählt `osgi.http.whiteboard.target` das gewünschte. Passt der Filter auf mehrere oder fehlt er, sind die Anwendungen in allen passenden erreichbar, und ein `JakartarsServiceRuntime` nennt die Adressen aller in `osgi.jakartars.endpoint`.
- Liegen eigene Servlets im selben Container, etwa eines mit dem Muster `/*`, braucht SJRWS einen eigenen `sjrws.context.path`, zum Beispiel `/rest` wie bisher. Dann belegt es nur die Pfade darunter. Ohne eigenen Pfad meldet SJRWS sein Servlet für die Wurzel mit dem niedrigsten `service.ranking` an: Ein fremdes Servlet auf `/*` gewinnt dort immer, unabhängig von der Startreihenfolge, und Resources der Standardanwendung sind dann nicht erreichbar. Anwendungen mit eigenem Basispfad behalten ihren Pfad.
- **Wer auf einem `ClientBuilder` Filter oder andere Extensions registriert, braucht ein eigenes Exemplar:** `@Reference(scope = ReferenceScope.PROTOTYPE_REQUIRED)`. Teilen sich zwei Komponenten einen Builder, meldet SJRWS die zweite Registrierung derselben Klasse mit „is already registered, the registration is ignored“, und die Einstellungen der einen wirken bei der anderen.
- **Services nie unter einem Lock an- oder abmelden, das ein eigener Service-Listener auch nimmt.** Das Whiteboard ändert bei jeder Änderung die Properties des `JakartarsServiceRuntime` (`service.changecount`), das Framework stellt dieses Ereignis synchron zu. Wer eine Anwendung unter einem Lock abmeldet und im Listener für den `JakartarsServiceRuntime` dasselbe Lock nimmt, blockiert das Update: Das Abmelden kehrt dann erst nach `sjrws.shutdown.timeout` zurück, mit einer WARNING, die genau diesen Fall nennt. Jersey fiel das nicht auf, weil es beim Abmelden nicht auf das Update wartet.
- Eigene Event-Streams aus `AsyncResponse` und `StreamingOutput` mit dem Typ `text/event-stream` laufen weiter wie bisher. Wird ihr Service abgemeldet oder das Whiteboard gestoppt, scheitert das nächste `write` oder `flush` mit einer `IOException`.
- `osgi.http.whiteboard.target` wird an die Servlets und Kontexte weitergereicht, die SJRWS anmeldet. Der Filter bleibt derselbe, zum Beispiel `(id=demowb)`.
- Jede Anwendung bekommt einen eigenen Servlet-Kontext und eigene [Sessions](./osgi#sessions).

### Der Name des Whiteboards

`jersey.jakartars.whiteboard.name` hat das alte Whiteboard nicht ausgewertet, sondern wie jede Eigenschaft der Konfiguration am `JakartarsServiceRuntime` veröffentlicht. Services konnten es damit in `osgi.jakartars.whiteboard.target` auswählen. SJRWS veröffentlicht ebenfalls alle Eigenschaften, deren Name nicht mit `sjrws.` beginnt. Wer einen solchen Filter benutzt, übernimmt die Eigenschaft unverändert in die neue Konfiguration oder wählt einen eigenen Namen:

```json
{
  "org.eclipse.osgitech.sjrws.whiteboard": {
    "sjrws.context.path": "rest",
    "jersey.jakartars.whiteboard.name": "demo"
  }
}
```

```java
@JakartarsWhiteboardTarget("(jersey.jakartars.whiteboard.name=demo)")
```

::: warning Drei Vorgaben sind anders
- `jersey.host` war nur ein Teil der veröffentlichten Adresse, der alte Server lauschte trotzdem an allen Adressen. `sjrws.host` bestimmt, wo der Server wirklich lauscht. Für Zugriffe von anderen Rechnern ist `0.0.0.0` nötig.
- Ohne `sjrws.context.path` liegen die Resources direkt unter `/` und nicht unter `/rest`.
- Ohne Angabe ist der Port `8080` und nicht `8181`.
:::

### Vorher und nachher

Eigener Server:

```json
{
  "JakartarsWhiteboardComponent": {
    "jersey.port": 8081,
    "jersey.jakartars.whiteboard.name": "demo",
    "jersey.context.path": "demo"
  }
}
```

```json
{
  "org.eclipse.osgitech.sjrws.whiteboard": {
    "sjrws.host": "0.0.0.0",
    "sjrws.port:Integer": 8081,
    "sjrws.context.path": "demo"
  }
}
```

Servlet Whiteboard mit Apache Felix HTTP. Der Block `org.apache.felix.http~demo` bleibt, wie er ist:

```json
{
  "JakartarsServletWhiteboardRuntimeComponent~demo": {
    "jersey.jakartars.whiteboard.name": "Demo Jakarta REST Whiteboard",
    "jersey.context.path": "rest",
    "osgi.http.whiteboard.target": "(id=demowb)"
  }
}
```

```json
{
  "org.eclipse.osgitech.sjrws.whiteboard": {
    "sjrws.context.path": "rest",
    "osgi.http.whiteboard.target": "(id=demowb)"
  }
}
```

Ob der Umstieg gelungen ist, zeigen die Schritte unter [Betrieb](./betrieb#lauft-es).

## Code

| Bisher | Mit SJRWS |
|---|---|
| `AbstractBinder`, `Factory`, `@RequestScoped` | [`ContextValueProvider`](./json#eigene-typen-fur-context) |
| `@Inject` mit HK2 | [`@Inject` für OSGi-Services](./inject), `@Reference` oder `@Context` |
| `ResourceConfig`, `ServerProperties`, `ClientProperties` | `Application`, `Feature` und die [Einstellungen](./konfiguration) |
| `org.glassfish.jersey.media.multipart` | `EntityPart` aus Jakarta REST |
| Clients über `ClientBuilder` als Service | unverändert, dazu [eigene Clients per Konfiguration](./osgi-client) |

Was sich beim Verhalten unterscheidet, steht unter [Kompatibilität](./tests#unterschiede-zum-whiteboard-auf-basis-von-jersey).
