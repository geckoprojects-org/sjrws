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

Bundles, die `jakarta.ws.rs` nur bis Version 4 importieren (`[3.1,4)`), müssen neu gebaut werden.

## Konfiguration

Die alten PIDs haben keine Wirkung. SJRWS kennt eine PID für alle Transporte: `org.eclipse.osgitech.sjrws.whiteboard`. Ohne Konfiguration startet der Server nicht, sie darf aber leer sein.

| `JakartarsWhiteboardComponent` | Vorgabe | SJRWS | Vorgabe |
|---|---|---|---|
| `jersey.schema` | `http` | entfällt, `https` folgt aus `sjrws.tls.*` | |
| `jersey.host` | `localhost` | `sjrws.host` | `localhost` |
| `jersey.port` | keine | `sjrws.port` | `8080` |
| `jersey.context.path` | `/rest` | `sjrws.context.path` | **leer** |
| `jersey.disable.sessions` | `true` | entfällt, eigene Server haben keine Sessions | |

| `JakartarsServletWhiteboardRuntimeComponent` | Vorgabe | SJRWS | Vorgabe |
|---|---|---|---|
| `jersey.context.path` | `/` | `sjrws.context.path` | leer |
| `osgi.http.whiteboard.target` | | gleicher Name | |

::: warning Zwei Vorgaben sind anders
- `jersey.host` war nur ein Teil der veröffentlichten Adresse, der alte Server lauschte trotzdem an allen Adressen. `sjrws.host` bestimmt, wo der Server wirklich lauscht. Für Zugriffe von anderen Rechnern ist `0.0.0.0` nötig.
- Ohne `sjrws.context.path` liegen die Resources direkt unter `/` und nicht unter `/rest`.
:::

Vorher und nachher:

```json
{
  "JakartarsWhiteboardComponent": {
    "jersey.port:Integer": 8081,
    "jersey.context.path": "rest"
  }
}
```

```json
{
  "org.eclipse.osgitech.sjrws.whiteboard": {
    "sjrws.host": "0.0.0.0",
    "sjrws.port:Integer": 8081,
    "sjrws.context.path": "rest"
  }
}
```

## Code

| Bisher | Mit SJRWS |
|---|---|
| `AbstractBinder`, `Factory`, `@RequestScoped` | [`ContextValueProvider`](./json#eigene-typen-fur-context) |
| `@Inject` mit HK2 | [`@Inject` für OSGi-Services](./inject), `@Reference` oder `@Context` |
| `ResourceConfig`, `ServerProperties`, `ClientProperties` | `Application`, `Feature` und die [Einstellungen](./konfiguration) |
| `org.glassfish.jersey.media.multipart` | `EntityPart` aus Jakarta REST |
| Clients über `ClientBuilder` als Service | unverändert, dazu [eigene Clients per Konfiguration](./osgi-client) |

Was sich beim Verhalten unterscheidet, steht unter [Kompatibilität](./tests#unterschiede-zum-whiteboard-auf-basis-von-jersey).
