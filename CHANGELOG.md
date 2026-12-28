# Änderungen

Alle wesentlichen Änderungen stehen hier. Die Versionen folgen [Semantic Versioning](https://semver.org/lang/de/), für die exportierten Pakete gilt das je Paket.

## 0.1.0 (in Arbeit)

Erster Stand, noch kein Release.

- Jakarta REST 4.0 und 5.0 (Milestone 2): Server und Client
- OSGi Jakarta REST Whiteboard nach Kapitel 151 mit Declarative Services
- Server-Transporte JDK, Jetty, Netty und Servlet, Client-Transporte JDK, Apache, Jetty und Netty
- konfigurierbare Clients in OSGi und `osgi.jakartars.client.select`
- optionale Module: `json.nano`, `json.b`, `inject`, `codec`
- Ergebnisse des Reviews vor dem ersten Release: `docs/review.md`
- Pakete und Bundles heißen `org.gecko.sjrws.*`, die PIDs `org.gecko.sjrws.whiteboard` und `org.gecko.sjrws.client`
- der Build ist ein bnd-Workspace mit Gradle; der Maven-Build liegt auf dem Branch `maven`
- bnd-Libraries `geckoSJRWS` (Workspace) sowie `enableSJRWS` und `enableSJRWSClient` (Projekt)
