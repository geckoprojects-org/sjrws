# OSGi-Services mit @Inject

Resources und Extensions, die selbst OSGi-Services sind, benutzen `@Reference`. Für Klassen, die SJRWS erzeugt, etwa aus `Application.getClasses()`, gibt es das Bundle `org.eclipse.osgitech.sjrws.inject`. Es braucht nur `jakarta.inject-api` und ist kein CDI-Container.

```java
@Path("rooms")
public class RoomResource {

	@Inject
	RoomService rooms;

	@Inject
	@Named("(language=de)")
	TextService texts;

	@Inject
	Optional<AuditService> audit;

	@GET
	public String get() {
		return texts.translate(rooms.first());
	}
}
```

- `@Inject` geht an Feldern, an Methoden mit einem Parameter und an einem Konstruktor.
- `@Named` enthält einen OSGi-Filter. Ohne Filter gewinnt der Service mit dem höchsten Ranking.
- `Optional` erlaubt, dass der Service fehlt.
- Nicht dabei sind Scopes, Events, Producer, Interceptors und `Provider<T>`.

## Lebensdauer

SJRWS holt den Service beim ersten Gebrauch im Request und gibt ihn zurück, sobald die Antwort vollständig ist, auch nach Fehlern, Zeitüberschreitungen und Verbindungsabbrüchen. Services mit Prototype-Scope bekommt jeder Request als eigene Instanz. Zwischen den Requests ist nichts belegt.

Das hat einen Preis bei Komponenten von Declarative Services, die nicht `immediate` sind und die sonst niemand benutzt: Sie werden mit jedem Request aktiviert und danach wieder deaktiviert. Ist das Aktivieren teuer, hilft `immediate = true` an der Komponente oder eine Resource als OSGi-Service mit `@Reference`, die den Service hält, solange sie selbst lebt.

Filter, Interceptors und andere Provider gibt es nur einmal für alle Requests. Sie bekommen einen Stellvertreter, der den Service des jeweiligen Requests benutzt. Deshalb muss der Typ dort ein Interface sein. `Optional` ist eine Klasse und geht dort nicht: Die Anwendung startet dann nicht, und die Meldung nennt die Stelle. In einem Provider injiziert man das Interface des Service selbst, fehlt er, endet der Request mit 503. `Optional` bleibt den Klassen vorbehalten, die es für jeden Request neu gibt.

Wird ein Service während eines Requests abgemeldet, wartet niemand auf das Ende dieses Requests. Muss das so sein, ist eine Resource als OSGi-Service die bessere Wahl.

## Wenn etwas fehlt

| Lage | Verhalten |
|---|---|
| Der Service fehlt gerade | Status 503 für Requests, die ihn brauchen, dazu eine Warnung im Log. Sobald er da ist, geht es ohne Neustart weiter |
| Der Service eines Filters fehlt | Status 503. Kein Request kommt ungeprüft durch |
| Die Injektion ist nie möglich, etwa wegen eines falschen Filters | Die Anwendung ist gesperrt, der Grund steht im DTO und im Log |
| Das Bundle `inject` fehlt | Die Anwendung ist gesperrt, bis es da ist |

Damit eine Anwendung beim Start ohne Fehlermeldung auf das Bundle wartet, verlangt sie es: `osgi.jakartars.extension.select=(osgi.jakartars.name=sjrws.inject)`.

Ohne OSGi oder mit einem anderen Verfahren lässt sich `InjectionProvider` aus `org.eclipse.osgitech.sjrws.spi` selbst implementieren und wie jeder andere Provider registrieren.
