# Kompatibilität und Tests

Kompiliert wird gegen Jakarta REST 4.0. Dieselben Bundles laufen auch mit 5.0, das noch nicht final ist (geprüft mit Milestone 2).

| Test | JDK | Jetty | Netty | Servlet |
|---|---|---|---|---|
| Eigene Tests ohne OSGi | ✓ | ✓ | ✓ | ✓ |
| Eigene Tests in OSGi | ✓ | ✓ | ✓ | ✓ |
| OSGi-TCK 151 | ✓ | ✓ | ✓ | ✓ |
| Jakarta REST TCK 4.0 | ✓ | ✓ | ✓ | |
| Jakarta REST TCK 5.0-M2 | ✓ | | | |

Nicht ausgeführt werden Tests, die einen Container mit Benutzerverwaltung, Servlets, JAXB, einen CDI-Container oder Bean Validation voraussetzen.

```sh
mvn verify                                  # Build, eigene Tests mit und ohne OSGi
mvn verify -Ptck                            # dazu OSGi-TCK und Jakarta REST TCK 4
mvn verify -Ptck,tck5                       # mit Jakarta REST 5
mvn verify -Ptck -Dtck.transport=netty      # mit einem anderen Transport
```

## Unterschiede zum Whiteboard auf Basis von Jersey

- Scheitert eine Extension beim Konfigurieren, wird nur sie als fehlerhaft gemeldet. Die Anwendung läuft weiter. Wer eine Extension zwingend braucht, verlangt sie mit `osgi.jakartars.extension.select`.
- Eine Resource ohne `@Path` erscheint unter den fehlerhaften Resources.
- `AbstractBinder` und andere Klassen aus Jersey und HK2 gibt es nicht. Für `@Context` ersetzt sie ein [`ContextValueProvider`](./json#eigene-typen-fur-context).
- Die PIDs `JakartarsWhiteboardComponent` und `JakartarsServletWhiteboardRuntimeComponent` haben keine Wirkung, siehe [Whiteboard](./osgi).

## Nicht unterstützt

- CDI und Bean Validation
- JAXB. XML gibt es als `Source`, sofern das Modul `java.xml` vorhanden ist
- `ClientBuilder.hostnameVerifier`
