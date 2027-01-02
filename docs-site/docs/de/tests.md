# Kompatibilität und Tests

Kompiliert wird gegen Jakarta REST 4.0. Dieselben Bundles laufen auch mit 5.0, das noch nicht final ist (geprüft mit Milestone 2).

| Test | JDK | Jetty | Netty | Servlet |
|---|---|---|---|---|
| Eigene Tests ohne OSGi | ✓ | ✓ | ✓ | ✓ |
| Eigene Tests in OSGi | ✓ | ✓ | ✓ | ✓ |
| OSGi-TCK 151 | ✓ | ✓ | ✓ | ✓ |
| Jakarta REST TCK 4.0 | ✓ | ✓ | ✓ | ✓ |
| Jakarta REST TCK 5.0-M2 | ✓ | | | |

## Umfang der TCKs

| | Jakarta REST 4.0.1 | Jakarta REST 5.0-M2 | OSGi 151 |
|---|---|---|---|
| Enthaltene Tests | 2804 | 2875 | 58 |
| Ausgeführt | 2701 | 2704 | 58 |
| Ausgeschlossen: JAXB | 94 | 97 | |
| Ausgeschlossen: Servlet-Container | 1 | 7 | |
| Ausgeschlossen: Benutzerverwaltung | 7 | 7 | |
| Ausgeschlossen: CDI und Bean Validation | | 59 | |
| Im TCK selbst abgeschaltet | 128 | 0 | |
| Übersprungen, weil eine Voraussetzung fehlt | | | 1 bis 2 |

Ein Test beider REST-TCKs hat einen Rückgabewert und wird deshalb von JUnit nie ausgeführt. Im OSGi-TCK entfällt der Test der Session-Isolation ohne Servlet-Container, und einer verlangt die Capability `osgi.contract`, die die API von Jakarta REST nicht hat.

Für die Spalte Servlet läuft das Jakarta REST TCK mit `-Ptck.transport=servlet` gegen `RestServlet` in einem Jetty, den die Tests von `server.servlet` starten. Das TCK kennzeichnet 40 Tests zu `ContainerRequestContext` als Tests für Servlet-Container. 39 davon brauchen keinen und laufen mit jedem Transport. Bei `server.jdk` entfällt einer davon: Er vergleicht Header-Namen mit Groß- und Kleinschreibung, und der Server des JDK schreibt `Header1` statt `header1`, was HTTP erlaubt. Der eine, der eine Eigenschaft im `HttpServletRequest` erwartet, und die 7 Tests mit Benutzerverwaltung bleiben überall ausgeschlossen. Die eigenen Tests in OSGi und das OSGi-TCK laufen im Servlet Whiteboard von Apache Felix HTTP, dort auch mit mehreren `HttpServiceRuntime`, einem fremden Servlet auf `/*` und Client-Zertifikaten, die der Container prüft.

Wegen der ausgeschlossenen Tests ist SJRWS nicht als konform zu Jakarta REST zertifiziert.

```sh
./gradlew build                                   # Bundles, eigene Tests mit und ohne OSGi, OSGi-TCK
./gradlew test                                    # nur die Tests ohne OSGi
./gradlew :org.gecko.sjrws.tests:testOSGi         # nur die eigenen Tests in OSGi, auf allen vier Transporten
./gradlew :org.gecko.sjrws.tck.osgi:testOSGi      # nur das OSGi-TCK
./gradlew :org.gecko.sjrws.tck.rest:tck           # Jakarta REST TCK 4
./gradlew :org.gecko.sjrws.tck.rest:tck -Ptck5    # mit Jakarta REST 5
./gradlew :org.gecko.sjrws.tck.rest:tck -Ptck.transport=netty -Ptck.client=apache   # mit anderen Transporten
./gradlew :org.gecko.sjrws.tck.rest:tck -Ptck.transport=servlet                     # im Servlet-Container
```

Der Build ist ein bnd-Workspace, den Gradle antreibt; der Wrapper lädt Gradle, installiert sein muss nur Java 25. Die Berichte liegen im Ordner `generated/test-reports` jedes Projekts. Das Modul für Fennec Codec hängt von Snapshots ab und wird nur auf Wunsch gebaut:

```sh
./gradlew :org.gecko.sjrws.codec.tests:build -Pcodec
```

## Unterschiede zum Whiteboard auf Basis von Jersey

- Scheitert ein Filter oder Feature, wird die Anwendung gesperrt. Andere Extensions fallen einzeln aus, siehe [Fehler finden](./troubleshooting).
- Eine Resource ohne `@Path` erscheint unter den fehlerhaften Resources.
- Ein Name Binding an einer Oberklasse oder einem Interface der Resource gilt auch für die abgeleitete Klasse. Die Spezifikation vererbt Annotationen an Klassen nicht, ein Filter würde dann stillschweigend nicht laufen.
- Ein Parameter, dessen Typ sich nicht aus einem String erzeugen lässt, steht schon beim Einrichten der Anwendung als Warnung im Log und nicht erst beim Request. Die Anwendung startet trotzdem, siehe [Fehler finden](./troubleshooting).
- `UriInfo.getMatchedResourceTemplate()` beginnt im Whiteboard mit dem Pfad aus `osgi.jakartars.application.base`.
- **Typ der Antwort ohne Vorgabe.** Erlauben sowohl `@Produces` als auch der `Accept`-Header des Requests jeden Typ (auch: `@Produces` ohne Wert, kein `Accept`), nennt die Spezifikation `application/octet-stream`. Jersey nimmt stattdessen den Typ des ersten passenden Writers. SJRWS nimmt den Typ der Writer nur, wenn er eindeutig ist: Ein `String` wird `text/plain`, auch in einer Fehlerantwort. Können die Writer die Entity in mehreren Formaten schreiben, etwa JSON und XML, bleibt es bei `application/octet-stream`. Verlässlich mit jeder Implementierung ist es, in `@Produces` die Formate zu nennen, das bevorzugte mit dem höchsten `qs`, und Antworten, die man selbst baut, mit `type(...)` zu versehen.
- `AbstractBinder` und andere Klassen aus Jersey und HK2 gibt es nicht. Für `@Context` ersetzt sie ein [`ContextValueProvider`](./json#eigene-typen-fur-context).
- Die PIDs `JakartarsWhiteboardComponent` und `JakartarsServletWhiteboardRuntimeComponent` haben keine Wirkung, siehe [Whiteboard](./osgi).

## Nicht unterstützt

- CDI und Bean Validation
- JAXB. XML gibt es als `Source`, sofern das Modul `java.xml` vorhanden ist
- `ClientBuilder.hostnameVerifier`
