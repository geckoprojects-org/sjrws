# OSGi Whiteboard

Das Whiteboard setzt Kapitel 151 des OSGi Compendium um. SJRWS besteht in OSGi aus Komponenten für Declarative Services, ohne OSGi wird davon nichts geladen.

## Bundles

- `org.eclipse.osgitech.sjrws.common`, `.client`, `.server`, `.whiteboard`
- ein Transport für den Server, zum Beispiel `org.eclipse.osgitech.sjrws.server.jdk`
- ein Transport für den Client, zum Beispiel `org.eclipse.osgitech.sjrws.client.jdk`
- `jakarta.ws.rs-api` 4.0 (5.0 braucht zusätzlich die CDI-API als Bundle, aber keinen Container)
- `org.osgi.util.promise` und `org.osgi.util.function`, die OSGi-API verlangt sie
- Declarative Services 1.5, zum Beispiel `org.apache.felix.scr` 2.2 zusammen mit `org.osgi.service.component` 1.5
- ein ConfigurationAdmin, zum Beispiel `org.apache.felix.configadmin`

Die API-Pakete `org.osgi.service.jakartars.*` bringen `whiteboard` und `client` selbst mit. Das Bundle `org.osgi.service.jakartars` 2.0.0 ist nicht nötig und lässt sich mit Jakarta REST 4 auch nicht auflösen.

## Den Server starten

**Der Server startet erst, wenn es eine Konfiguration gibt.** Sie darf leer sein, dann gelten die [Standardwerte](./konfiguration). So öffnet sich kein Port ungefragt, und der Server startet nicht erst mit Standardwerten und dann noch einmal mit den richtigen.

```json
{
  ":configurator:resource-version": 1,
  "org.eclipse.osgitech.sjrws.whiteboard": {
    "sjrws.port:Integer": 8080
  }
}
```

Startet der Server nicht, zeigt `scr:info org.eclipse.osgitech.sjrws.whiteboard.Whiteboard` in der Gogo-Shell, ob die Konfiguration oder ein Transport fehlt. Ist eine geänderte Konfiguration ungültig, läuft der Server mit der vorherigen weiter, und der Grund steht im Log.

| Eigenschaft | Bedeutung |
|---|---|
| `sjrws.context.path` | Pfad vor allen Anwendungen |
| alle anderen eigenen Namen | werden am `JakartarsServiceRuntime` veröffentlicht, außer Passwörtern |

Gibt es mehrere Transporte, gewinnt der mit dem höchsten `service.ranking`. Verschwindet er, übernimmt der nächste.

## Resources und Extensions

```java
@Component(service = Hello.class, scope = ServiceScope.PROTOTYPE)
@JakartarsResource
@Path("hello")
public class Hello {
	@GET
	public String get() {
		return "Hallo";
	}
}
```

Eine Resource mit `ServiceScope.PROTOTYPE` lebt genau einen Request lang und darf Request-Parameter als Felder haben. Ein Singleton wird von allen Requests geteilt, bei ihm wird nur `@Context` gesetzt.

## Servlet Whiteboard

Mit `org.eclipse.osgitech.sjrws.server.servlet` läuft das REST Whiteboard im vorhandenen Servlet Whiteboard, zum Beispiel Apache Felix HTTP. Eigenschaften, die mit `osgi.http.whiteboard.` beginnen, werden an das Servlet weitergereicht. Damit lässt sich zum Beispiel ein Servlet-Kontext auswählen.

Jede Anwendung sieht nur ihre eigenen Session-Attribute. `invalidate()` beendet die Session für alle.
