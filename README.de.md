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
```

## Dokumentation

Die Dokumentation liegt unter [`docs-site/docs/de`](docs-site/docs/de), am besten beginnt man mit [Erste Schritte](docs-site/docs/de/getting-started.md). Lokal ansehen: `cd docs-site && npm ci && npm run docs:dev`.

Die Anforderungen stehen in [`docs/requirements.md`](docs/requirements.md), die Gründe für Entscheidungen in den [Issues](https://github.com/geckoprojects-org/sjrws/issues?q=label%3Adecision).

## Bauen

```sh
mvn verify            # Build, eigene Tests mit und ohne OSGi
mvn verify -Ptck      # dazu OSGi-TCK und Jakarta REST TCK
mvn verify -Pcodec    # dazu das Modul für Fennec Codec (Snapshots)
performance/run.sh    # Vergleich mit dem Whiteboard auf Basis von Jersey
```

## Lizenz

[Eclipse Public License 2.0](LICENSE)
