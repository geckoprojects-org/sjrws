# OSGi Whiteboard

Das Whiteboard setzt Kapitel 151 des OSGi Compendium um. SJRWS besteht in OSGi aus Komponenten für Declarative Services, ohne OSGi wird davon nichts geladen.

## Bundles

- `org.gecko.sjrws.common`, `.server`, `.whiteboard`, für Clients dazu `.client`
- ein Transport für den Server, zum Beispiel `org.gecko.sjrws.server.jdk`
- ein Transport für den Client, zum Beispiel `org.gecko.sjrws.client.jdk`
- `jakarta.ws.rs-api` 4.0 (5.0 braucht zusätzlich die CDI-API als Bundle, aber keinen Container)
- `org.osgi.util.promise` und `org.osgi.util.function`, die OSGi-API verlangt sie
- Declarative Services 1.5, zum Beispiel `org.apache.felix.scr` 2.2 zusammen mit `org.osgi.service.component` 1.5
- ein ConfigurationAdmin, zum Beispiel `org.apache.felix.configadmin`

Die API-Pakete `org.osgi.service.jakartars.*` bringen `whiteboard` und `client` selbst mit. Das Bundle `org.osgi.service.jakartars` 2.0.0 ist nicht nötig und lässt sich mit Jakarta REST 4 auch nicht auflösen.

## In einem bnd-Workspace {#bnd-library}

Für bnd-Workspaces bringt SJRWS zwei Libraries mit. Das Bundle `org.gecko.sjrws.library.workspace` muss in einem Repository des Workspace liegen, zum Beispiel in dessen Maven-Index als `org.geckoprojects.sjrws:org.gecko.sjrws.library.workspace:<version>`. Dann ergänzt eine Zeile in `cnf/build.bnd` ein Repository mit allen Bundles von SJRWS in dieser Version und mit den Bibliotheken, die sie zur Laufzeit brauchen (Jakarta REST API, Promises, Jetty, Netty, Apache HttpClient, JSON):

```
-library: geckoSJRWS
```

In der `bnd.bnd` eines Projekts legt eine zweite Library die APIs auf den Build-Pfad, und nichts von der Implementierung:

```
-library: enableSJRWS          # Jakarta REST und das Jakarta REST Whiteboard, für Resources und Extensions
-library: enableSJRWSClient    # Jakarta REST und die Client-API der OSGi-Spezifikation
```

Welche Bundles laufen, entscheidet wie üblich die `.bndrun`-Datei, siehe [Bundles](#bundles) oben.

## Den Server starten

**Der Server startet erst, wenn es eine Konfiguration gibt.** Sie darf leer sein, dann gelten die [Standardwerte](./configuration). So öffnet sich kein Port ungefragt, und der Server startet nicht erst mit Standardwerten und dann noch einmal mit den richtigen.

```json
{
  ":configurator:resource-version": 1,
  "org.gecko.sjrws.whiteboard": {
    "sjrws.port:Integer": 8080
  }
}
```

Startet der Server nicht, zeigt `scr:info org.gecko.sjrws.whiteboard.Whiteboard` in der Gogo-Shell, ob die Konfiguration oder ein Transport fehlt. Ist eine geänderte Konfiguration ungültig, läuft der Server mit der vorherigen weiter, und der Grund steht im Log.

Ist der Port belegt, steht das einmal als `ERROR` im Log. Bis der Server läuft, gibt es keinen `JakartarsServiceRuntime`. SJRWS versucht es von selbst wieder, erst nach einer Sekunde, dann in wachsenden Abständen bis höchstens 30 Sekunden. Oft hält nur der vorherige Prozess den Port noch kurz. Sonst hilft es, das andere Programm zu beenden oder `sjrws.port` zu ändern.

| Eigenschaft | Bedeutung |
|---|---|
| `sjrws.context.path` | Pfad vor allen Anwendungen |
| alle Namen, die nicht mit `sjrws.`, `.`, `service.` oder `component.` beginnen | werden am `JakartarsServiceRuntime` veröffentlicht. Die `sjrws.*`-Eigenschaften nie, sie können Passwörter enthalten |

Ändern sich nur Eigenschaften für den `JakartarsServiceRuntime`, läuft der Server weiter, und offene Verbindungen bleiben bestehen. Jede Änderung an `sjrws.*` startet ihn neu. Alle Einstellungen stehen unter [Konfiguration](./configuration), Aufbau und Fehlersuche unter [Betrieb](./operations).

Der `JakartarsServiceRuntime` wird registriert, bevor die erste Anwendung erreichbar ist. Erst dann kennt das Whiteboard alle seine Eigenschaften, zum Beispiel `service.id`, mit denen ein Filter es in `osgi.jakartars.whiteboard.target` auswählen kann. Sein DTO ist in diesem Moment noch leer, die Anwendungen folgen mit dem nächsten `service.changecount`.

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

Filter in `osgi.jakartars.application.select`, `osgi.jakartars.extension.select` und `osgi.jakartars.whiteboard.target` beachten bei den Namen der Eigenschaften keine Groß- und Kleinschreibung, wie überall in OSGi.

### Die Standardanwendung

Resources ohne `osgi.jakartars.application.select` gehören zur Anwendung `.default` unter `/`. Ein eigener `Application`-Service mit dem Namen `.default` ersetzt sie. Das gilt auch, wenn dieser Service selbst nicht benutzt werden kann, etwa weil er fehlerhaft oder gesperrt ist: Seine Resources landen dann nicht stillschweigend in der eingebauten Anwendung, sondern sind nicht erreichbar, und der Grund steht im DTO. Die Spezifikation legt diesen Fall nicht fest.

### `@Context` in eigenen Threads

Parameter einer Resource-Methode und Felder einer Instanz, die nur einen Request lang lebt, bekommen für `UriInfo`, `HttpHeaders`, `Request`, `SecurityContext`, `ResourceInfo` und `ContainerRequestContext` den Wert des Requests selbst. Er gilt in jedem Thread, auch in einem, den die Anwendung startet, und zwar bis die Antwort vollständig ist.

Was sich alle Requests teilen, also Singletons, Filter und andere Provider, bekommt einen Stellvertreter. Er findet den Request nur in dem Thread, der ihn bearbeitet, und in allem, was SJRWS selbst aufruft: Filter, Interceptors, `MessageBodyWriter`, `TimeoutHandler`, `CompletionCallback`, `ConnectionCallback` und das Schreiben von Events, egal welcher Thread sie sendet. In einem eigenen Thread der Anwendung meldet der Stellvertreter `IllegalStateException`. Wer dort Werte des Requests braucht, liest sie vorher aus oder nimmt sie als Parameter der Methode entgegen. Dasselbe gilt für `ResourceContext`, für Werte eines `ContextValueProvider` und für Objekte des Transports wie `HttpServletRequest`.

### `@PostConstruct` und `@PreDestroy`

Für Instanzen, die SJRWS selbst erzeugt, ruft es Methoden ohne Parameter mit `jakarta.annotation.PostConstruct` und `jakarta.annotation.PreDestroy` auf. Eine weitere Abhängigkeit braucht es dafür nicht.

| Instanz | `@PostConstruct` | `@PreDestroy` |
|---|---|---|
| Resource oder Sub-Resource aus einer Klasse, je Request | nach der Injektion, vor der Methode | sobald die Antwort vollständig ist, auch nach Fehlern und Abbrüchen |
| Provider oder Feature aus `Application.getClasses()` | wenn die Anwendung eingerichtet wird | wenn die Anwendung ersetzt oder beendet ist und ihr letzter Request fertig ist |

Für OSGi-Services und für Instanzen aus `getSingletons()` gilt das nicht, ihren Lebenszyklus bestimmt, wer sie erzeugt hat.

## Servlet Whiteboard

Mit `org.gecko.sjrws.server.servlet` läuft das REST Whiteboard im vorhandenen Servlet Whiteboard, zum Beispiel Apache Felix HTTP. Eigenschaften, die mit `osgi.http.whiteboard.` beginnen, werden an das Servlet weitergereicht. Damit lässt sich zum Beispiel ein Servlet-Kontext auswählen.

Gibt es mehrere `HttpServiceRuntime`, wählt `osgi.http.whiteboard.target` in der Konfiguration des Whiteboards die gewünschten aus, zum Beispiel `(id=demowb)`. `osgi.jakartars.endpoint` nennt genau die Adressen der ausgewählten, und folgt ihnen, wenn sie sich ändern. Ohne den Filter sind es alle. Passt er auf keinen, gibt es keinen `JakartarsServiceRuntime`, bis ein passender erscheint, siehe [Konfiguration](./configuration#nur-bestimmte-transporte).

Teilt sich das Whiteboard den Container mit Servlets anderer, bekommt es mit `sjrws.context.path` einen eigenen Pfad und belegt dann nur diesen. TLS und Client-Zertifikate sind Sache des Containers, `sjrws.tls.*` wird hier abgelehnt. Das vom Container geprüfte Zertifikat liest die Anwendung aus `@Context HttpServletRequest` mit dem Attribut `jakarta.servlet.request.X509Certificate`.

### Sessions

Jede Anwendung bekommt ein eigenes Servlet und einen eigenen Servlet-Kontext unter ihrem Pfad. Damit hat sie auch eigene Sessions: `invalidate()` beendet nur die Session dieser Anwendung. Die Anwendung an der Wurzel `/` liegt im Standardkontext des Containers.

Mit `sjrws.session.shared=true` teilen sich alle Anwendungen des Whiteboards einen Kontext und die Sessions. Das gilt auch, wenn die Konfiguration mit `osgi.http.whiteboard.context.select` einen Kontext vorgibt. Beides steht beim Start im Log. Eine Schwachstelle in einer Anwendung betrifft dann auch die Sessions der anderen.

- Für eine gemeinsame Anmeldung ist OpenID Connect der bessere Weg als gemeinsame Sessions.
- Nach der Anmeldung sollte die Anwendung `HttpServletRequest.changeSessionId()` aufrufen. Sonst könnte jemand eine vorher bekannte Session-ID weiterverwenden (Session Fixation).

::: warning Servlet-Filter gelten nur in ihrem Kontext
Ein Servlet-Filter, etwa für die Anmeldung, wirkt ohne weitere Angabe nur im Standardkontext und damit **nicht** für Anwendungen mit eigenem Kontext. Er muss diese auswählen, zum Beispiel mit `osgi.http.whiteboard.context.select=(osgi.http.whiteboard.context.name=*)` für alle Kontexte. Sicherer ist ein `ContainerRequestFilter` zusammen mit `osgi.jakartars.extension.select`: Fehlt er, ist die Anwendung nicht erreichbar.
:::
