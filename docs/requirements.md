# SJRWS (Small Jakarta RESTful Web Services): Anforderungen

Stand: 2026-12-26

**Ziel:** eine leichtgewichtige Jakarta-REST-Implementierung (Client und Server), die auf einem Raspberry Pi gut läuft.
Sie kommt ohne Jersey und HK2 aus, funktioniert in reinem Java SE und ist von Anfang an für OSGi entworfen.

Leitkriterium bei jeder Abwägung ist der **Ressourcenverbrauch**: Speicher, Startzeit, Threads, Anzahl und Größe der Bundles.

## 1. Plattform und Standards

| ID | Anforderung |
|---|---|
| P-1 | Build und Laufzeit: Java 25. |
| P-2 | Build mit Maven. OSGi-Metadaten erzeugt bnd. |
| P-3 | Kompatibel mit Jakarta REST **4.0** und **5.0**. Kompiliert wird gegen 4.0.0 (final), dasselbe Artefakt muss mit 5.0 laufen. |
| P-4 | Umgesetzt wird zuerst, was die Spezifikation verlangt. Optionales kommt danach und als eigenes Modul. |
| P-5 | OSGi: Jakarta REST Whiteboard, OSGi Compendium Kapitel 151. |
| P-6 | Name **SJRWS**. Namespace wie bei der bestehenden Implementierung: groupId `org.geckoprojects.sjrws`, Pakete und Bundles `org.gecko.sjrws.*`. |

## 2. Architektur

| ID | Anforderung |
|---|---|
| A-1 | Alle Module außer dem Whiteboard funktionieren **ohne OSGi**. Der Kern braucht zur Laufzeit keine Klasse aus `org.osgi.*`, OSGi ist eine Schicht darüber. |
| A-2 | Das Design ist für OSGi optimiert: dynamisches Kommen und Gehen von Services, keine Classloader-Tricks, kein erzwungenes SPI Fly, keine Fragment-Bundles. |
| A-2a | **Der OSGi-Lebenszyklus muss absolut korrekt sein.** Das gilt für das An- und Abmelden und das Ändern von Resources, Extensions und Applications, siehe Abschnitt 2.1. |
| A-3 | **Strikte Trennung der Bundles.** Der Client ist allein nutzbar, der Server ist allein nutzbar. |
| A-4 | Die Server-Variante für OSGi (Whiteboard) bringt den Client mit. |
| A-5 | Der HTTP-Server ist austauschbar. Der Server-Kern kennt nur eine Transport-Schnittstelle. |
| A-6 | Es gibt vier Transport-Module, siehe unten. |
| A-7 | Client-Transporte sind eigene Bundles: JDK (Voreinstellung), Apache HttpClient, Jetty, Netty. |
| A-8 | Server- und Client-Transporte haben eine gemeinsame, dokumentierte API, sodass weitere Adapter (Netty, Apache HttpClient) von außen möglich sind. Das gilt auch für die Konfiguration einschließlich TLS. |
| A-9 | Die SOLID-Prinzipien werden eingehalten. |
| A-10 | Konfiguration ist für Endanwender einfach: ein Satz Eigenschaften mit sinnvollen Standardwerten, gleich mit und ohne OSGi. |

### Transport-Module

| Modul | Basis | Einsatz |
|---|---|---|
| `server.jdk` | `jdk.httpserver` | Standard, keine zusätzlichen Abhängigkeiten |
| `server.jetty` | Jetty Core, ohne Servlet-Schicht | wenn Jetty bereits vorhanden ist |
| `server.netty` | Netty, optional mit nativem Transport | hohe Last, viele Verbindungen |
| `server.servlet` | Jakarta Servlet, in OSGi über das Servlet Whiteboard | Integration in bestehende Container |

### 2.1 Dynamik der Services (OSGi)

| ID | Anforderung |
|---|---|
| D-1 | Wenn `unregister()` zurückkehrt, nimmt der Endpunkt keine neuen Requests für den Service mehr an. |
| D-2 | Requests, die gerade laufen, dürfen zu Ende laufen. Das Abmelden wartet darauf, aber nur begrenzt. Ein Request, der seinen eigenen Service abmeldet, darf nicht blockieren. |
| D-3 | Offene SSE-Verbindungen und ausgesetzte asynchrone Antworten eines abgemeldeten Service werden beendet. |
| D-4 | Jeder geholte Service wird genau einmal zurückgegeben, und zwar erst, wenn kein Request ihn mehr benutzt. Prototype-Resources leben genau einen Request lang. |
| D-5 | Verschwindet eine Extension, verschwinden auch die Services, die sie über `osgi.jakartars.extension.select` verlangen. Sie laufen nie ohne diese Extension. Kommt sie zurück, sind sie wieder da. |
| D-6 | Änderungen an einer Application lassen alle anderen unberührt. Der Austausch ist atomar, es gibt keinen Zustand dazwischen. |
| D-7 | Kein Aufruf ins Framework oder in fremden Code, während ein Lock gehalten wird. |
| D-8 | Nach dem Stoppen des Bundles bleiben keine Services, Threads oder Ports zurück. |
| D-9 | Das Kommen und Gehen des Transports und Änderungen der Konfiguration folgen denselben Regeln. |
| D-10 | Extensions lassen sich auch an **benannte Clients** binden (`osgi.jakartars.client.select`), siehe Dokumentation zur Client-Bindung. |
| D-11 | Der Server startet nur mit einer (auch leeren) Konfiguration. Beim Start gibt es keine unnötigen An- und Abmeldungen, das wird gemessen. |
| D-12 | Referenzen sind verpflichtend, wo etwas gebraucht wird, und im Whiteboard mehrfach und dynamisch. |

## 3. Abhängigkeiten

| ID | Anforderung |
|---|---|
| B-1 | Die Implementierung hängt höchstens von **API**-Artefakten ab, nie von anderen Implementierungen. Ausnahme sind Adaptermodule, deren Zweck genau diese Bibliothek ist (Jetty, Netty, nanojson, EMF Codec). |
| B-2 | Kein Jersey, kein HK2, kein CDI-Container, kein Logging-Framework (stattdessen `System.Logger`). |
| B-3 | In OSGi DS-Komponenten statt `BundleActivator`. SCR und ConfigurationAdmin sind dort Pflicht, Configurator und Servlet-API nicht. Ohne OSGi wird nichts davon gebraucht. |
| B-4 | JSON ist optional und austauschbar, siehe Abschnitt 4. |

## 4. Entity Provider

| ID | Anforderung |
|---|---|
| E-1 | Die in der Spezifikation vorgeschriebenen Standard-Provider sind im Kern enthalten. |
| E-2 | Leichtgewichtiges JSON-Modul auf Basis von **nanojson**. |
| E-3 | Anbindung für JSON-P und JSON-B nur gegen deren APIs, als eigenes optionales Modul. |
| E-4 | Die vorhandenen Message Body Reader und Writer des **EMF Codec** (`org.eclipse.fennec.codec.rest`) sind ohne Jersey und HK2 nutzbar. Sie liegen in `org.eclipse.fennec.codec.rest.base`, das optionale Modul `codec` verbindet sie mit SJRWS. |
| E-5 | `@Inject` für OSGi-Services in Klassen, die SJRWS erzeugt, als optionales Modul ohne CDI. Jeder Service wird genau einmal zurückgegeben. |

## 5. Sicherheit und Datenschutz

Security und Privacy **by Design und by Default**, nach den Richtlinien von OWASP (ASVS, REST Security Cheat Sheet).
Unsichere Einstellungen sind möglich, müssen aber immer bewusst gesetzt werden.

| ID | Anforderung |
|---|---|
| S-1 | Der Server bindet standardmäßig nur an Loopback. |
| S-2 | Begrenzt sind: Größe von Body, Headern und Multipart-Teilen, Zahl gleichzeitiger Requests, Dauer des Request-Empfangs. |
| S-3 | Fehlerantworten enthalten keine Stacktraces, Klassennamen oder internen Meldungen. Eine Fehler-ID verbindet Antwort und Log. |
| S-4 | Sichere Antwort-Header sind voreingestellt (`X-Content-Type-Options`, `Cache-Control: no-store`, `Content-Security-Policy`, bei TLS auch HSTS). |
| S-5 | Schutz vor Header-Injection, Path-Traversal, Request-Smuggling, Host-Header-Angriffen und DNS-Rebinding. |
| S-6 | XML wird ohne DTD und ohne externe Entitäten verarbeitet. |
| S-7 | `X-Forwarded-*` wird ignoriert, kein CORS, solange nicht konfiguriert. Eigene Server haben keine Sessions. Im Servlet Whiteboard hat jede Anwendung ihre eigenen, außer mit `sjrws.session.shared`. |
| S-8 | Der Client prüft Zertifikat und Hostnamen immer, folgt keinen Redirects und hat Timeouts. |
| S-9 | Logs enthalten keine Query-Strings, Header-Werte, Bodies oder Client-Adressen. |
| S-10 | TLS mindestens in Version 1.2. |
| S-11 | Die OWASP Top 10 gelten für die Entwicklung und die CI: SBOM, Prüfung auf bekannte Schwachstellen, CodeQL, Actions per SHA festgelegt, minimale Rechte, keine Geheimnisse im Repository. |

## 6. Tests

| ID | Anforderung |
|---|---|
| T-1 | OSGi-TCK `org.osgi.test.cases.jakartars` ist grün. |
| T-2 | Jakarta-REST-TCK in Version **4.0** und **5.0** wird ausgeführt. |
| T-3 | Die TCKs laufen für jeden Transport. |
| T-4 | Zusätzlich gibt es Unit-Tests ohne OSGi, insbesondere für die Sicherheitsvorgaben. |
| T-5 | Speicher, Threads, Startzeit, Durchsatz und Latenz werden unter hoher Last und mit knappen Ressourcen (Container) gemessen und mit der Jersey-Variante verglichen, siehe `performance/`. |
| T-6 | Eigene JUnit-Tests neben den TCKs, ohne OSGi und mit osgi-test. |
| T-7 | Vor dem ersten Release gibt es ein vollständiges Review nach [review.md](review.md): Codequalität, Ressourcen, Nebenläufigkeit, OWASP und Lasttests im Vergleich zu Jersey. |

### Build und Veröffentlichung

| ID | Anforderung |
|---|---|
| V-1 | bnd 7.4. Jenkins veröffentlicht Snapshots und Releases im DIM-Nexus und bei Sonatype (Maven Central). |
| V-2 | Der Standard-Branch ist `snapshot`. |
| V-3 | Die Dokumentation wird mit VitePress gebaut (`docs-site`). |

## 7. Referenzen

Nur zum Nachschlagen, unter `repositories/`:

| Ordner | Quelle |
|---|---|
| `jersey` | eclipse-ee4j/jersey, 4.0.3 |
| `glassfish-hk2` | eclipse-ee4j/glassfish-hk2, 4.0.3 |
| `jakarta-rest` | jakartaee/rest, Branch 4.0.0 (API, Spezifikation, TCK) |
| `org.osgi.service.jakartars` | osgi/org.osgi.service.jakartars, `main` (API, Spezifikation, TCK) |
| `jakartarest-osgi` | die bestehende Jersey-Implementierung |
| `resteasy` | RESTEasy, Vorbild für die Ausführung des Jakarta-TCK |

## 8. Befunde, die das Design beeinflussen

1. **`jakarta.ws.rs-api` 5.0-M2 importiert in OSGi zwingend `jakarta.enterprise.inject`, `jakarta.enterprise.util` und `jakarta.inject`.**
   Wer 5.0 in OSGi nutzt, braucht also die CDI-API als Bundle, aber keinen CDI-Container.
   Für kleine Geräte ist 4.0 deshalb die sparsamere Wahl.
2. **5.0 ist noch nicht final** (Stand: Milestone 2). Neu verpflichtend sind bisher `getHeaderString(String, String)` und ein Provider für `java.nio.file.Path`.
3. **Die veröffentlichte OSGi-API `org.osgi.service.jakartars` 2.0.0 importiert `jakarta.ws.rs` nur in `[3.0,4)`** und lässt sich mit 4.0 nicht auflösen.
   Unsere Bundles exportieren diese API-Pakete daher selbst mit passendem Bereich.
4. **nanojson unterstützt keine Jakarta-API**, weder JSON-P noch JSON-B. Es bringt eigene Klassen mit (`JsonObject`, `JsonArray`), ist dafür 32 KB groß und ohne Abhängigkeiten.
   Es bildet keine Java-Objekte ab. OSGi-Metadaten sind seit 1.10 enthalten.
5. **`org.eclipse.fennec.codec.rest` importiert Jersey-Pakete zwingend** und `jakarta.ws.rs` nur in `[3.1,4)`. Betroffen ist nur `CodecResourceSetFeature` mit seinem Supplier. Seit der Aufteilung im Codec enthält `org.eclipse.fennec.codec.rest.base` alles andere und ist frei davon. Das Modul `codec` ergänzt den fehlenden Teil.
6. **Der Session-Test des OSGi-TCK wird ohne Servlet-API übersprungen.** Das sieht das TCK ausdrücklich so vor. Für `server.servlet` muss er laufen.

## 9. Offene Punkte

| Punkt | Vorschlag |
|---|---|
| Authentifizierung und Autorisierung | nicht Teil des Kerns, Anwendungen setzen den `SecurityContext` im Filter |
| Modul `codec` in Releases | erst wenn es Fennec Codec als Release gibt |
