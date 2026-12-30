# SJRWS: Small Jakarta RESTful Web Services

[English](README.md)

Eine kleine Jakarta-REST-Implementierung: Client, Server und OSGi Whiteboard. Ohne Jersey und HK2, mit und ohne OSGi, auch für den Raspberry Pi.

- Jakarta REST 4.0, läuft auch mit 5.0 (geprüft mit Milestone 2)
- OSGi Jakarta REST Whiteboard (Compendium, Kapitel 151), dazu Extensions für benannte Clients
- vier Transporte für den Server (JDK, Jetty, Netty, Servlet) und vier für den Client (JDK, Apache, Jetty, Netty)
- optional: JSON, OSGi-Services mit `@Inject`, EMF mit Eclipse Fennec Codec
- Java 25, ein virtueller Thread je Request
- sicher voreingestellt: nur Loopback, Grenzen für alles, was ein Client schicken kann

```java
SeBootstrap.start(App.class).toCompletableFuture().join();
Thread.currentThread().join();
```

## Dokumentation

Die Dokumentation liegt unter [`docs-site/docs/de`](docs-site/docs/de), am besten beginnt man mit [Erste Schritte](docs-site/docs/de/getting-started.md). Lokal ansehen: `cd docs-site && npm ci && npm run docs:dev`.

Die Anforderungen stehen in [`docs/requirements.md`](docs/requirements.md), die Gründe für Entscheidungen in den [Issues](https://github.com/geckoprojects-org/sjrws/issues?q=label%3Adecision).

## Bauen

```sh
./gradlew build                            # Bundles, eigene Tests mit und ohne OSGi, OSGi-TCK
./gradlew :org.gecko.sjrws.tck.rest:tck    # das Jakarta REST TCK
performance/run.sh                         # Vergleich mit dem Whiteboard auf Basis von Jersey
```

Der Build ist ein [bnd-Workspace](https://bnd.bndtools.org), den Gradle antreibt, und braucht nur Java 25. Weitere Aufrufe, zum Beispiel für die anderen Transporte und für das Modul für Fennec Codec, stehen in [Tests und Konformität](docs-site/docs/de/tests.md). Der frühere Maven-Build bleibt auf dem Branch `maven` erhalten und wird nicht gepflegt.

## Lizenz

[Eclipse Public License 2.0](LICENSE)
