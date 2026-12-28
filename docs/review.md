# Review vor dem ersten Release

**Status: erste Durchsicht abgeschlossen, Befunde stehen in Abschnitt 13. Behoben ist noch nichts.**

Das Review umfasst den gesamten eigenen Code: alle Module, die Tests, die Skripte in `performance/` und die CI. Generierter Code (`src-gen*`) gehört nicht dazu.

## 1. Ablauf

1. Die Implementierung ist fertig, siehe Startbedingungen.
2. Der Projektverantwortliche bekommt Bescheid **und kann vorher das Modell wechseln**. Das Review beginnt erst nach seiner Antwort.
3. Befunde sammeln, ohne gleich zu ändern. Jeder Befund kommt in die Tabelle in Abschnitt 13.
4. Befunde nach Schwere beheben, zu jedem Fehler gehört ein Test, der ihn vorher zeigt.
5. Alle Tests, alle TCKs und die Messungen wiederholen und mit den Werten vor dem Review vergleichen.

### Startbedingungen

- [ ] Alle Entscheidungen aus den Issues sind umgesetzt
- [ ] Eigene Tests, OSGi-TCK und Jakarta-REST-TCK 4 und 5 sind auf allen Transporten grün
- [ ] Dokumentation ist auf dem Stand des Codes
- [ ] Ausgangswerte für Speicher, Threads, Startzeit, Durchsatz und Latenz sind gemessen

## 2. Codequalität

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-1 | Keine unnützen Codezeilen: toter Code, unbenutzte Parameter, überflüssige Prüfungen, Kommentare ohne Aussage | Durchsicht, Warnungen des Compilers, CodeQL |
| R-2 | Keine unnützen Ausführungen: nichts wird je Request berechnet, was einmal reicht | Durchsicht des Wegs eines Requests, Profil der CPU und der Allokationen |
| R-3 | Keine doppelten Aktualisierungen: eine Änderung führt zu genau einem Umbau | Test zählt Umbauten und `service.changecount` je Ereignis |
| R-4 | Wenig doppelter Code, besonders zwischen den Transporten und zwischen Server- und Client-Whiteboard | Suche nach Duplikaten, zum Beispiel mit PMD CPD |
| R-5 | Bordmittel von Java statt eigener Lösungen, solange sie nicht mehr Ressourcen brauchen | Durchsicht aller Hilfsklassen |
| R-6 | SOLID: eine Aufgabe je Klasse, Erweiterung über die SPI, kleine Schnittstellen, keine Abhängigkeit vom Kern auf Transporte oder OSGi | Durchsicht, Abhängigkeiten der Pakete |
| R-7 | Jede Exception hat eine Meldung mit Ursache, Folge und Abhilfe. Keine wird stillschweigend verschluckt | Durchsicht aller `catch`-Blöcke und aller `throw`-Stellen |

## 3. Ressourcen und Lebenszyklus

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-10 | Alles wird freigegeben, auch im Fehlerfall: Services, Streams, Verbindungen, Threads, Timer, Class Loader | Durchsicht aller Paare aus Holen und Zurückgeben, Dauertest mit Vergleich des Heaps |
| R-11 | Komponenten werden nicht unnötig deaktiviert und aktiviert, auch nicht beim Start und bei Konfigurationsänderungen | Test zählt Aktivierungen je Komponente bei verschiedenen Startreihenfolgen |
| R-12 | Kein unnötiger Thread: jeder Platform-Thread und jeder Thread-Wechsel hat einen dokumentierten Grund | Liste aller Threads im Leerlauf und unter Last, je Transport |
| R-13 | Empfehlungen für knappe Ressourcen: Grenzen, `ExecutorService`, Speicher der JVM, passender Transport | Eigene Seite in der Dokumentation, jede Empfehlung ist gemessen |
| R-14 | Eigene `ExecutorService` der Anwendung werden benutzt, aber nie beendet | Test mit begrenztem Executor auf Client und Server |
| R-15 | Der reservierte Speicher ist begrenzt, je Request, je Verbindung und insgesamt | Rechnung aus den Grenzen, Messung mit kleinem Heap |

## 4. Nebenläufigkeit

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-20 | Keine Race Conditions: jedes gemeinsam benutzte Feld ist unveränderlich, `volatile` mit einem Schreiber oder durch genau ein Lock geschützt | Tabelle aller veränderlichen Felder mit ihrem Schutz |
| R-21 | Keine Deadlocks: kein fremder Code und kein Aufruf des Frameworks unter einem Lock | Durchsicht aller Locks |
| R-22 | Kein blockierter Carrier Thread und kein endloses Warten | JFR-Ereignisse für virtuelle Threads, Durchsicht aller Wartestellen auf eine Frist |
| R-23 | Services kommen und gehen unter Last, ohne Fehler für andere Requests | Lasttest mit gleichzeitigen Änderungen, viele Wiederholungen |

Bekannte kritische Stellen: Rückgabe einer Verbindung in `client.netty` (dort gab es bereits eine Race), Austausch der Anwendungen, `WhiteboardService`, Wechsel eines Client-Transports.

## 5. Sicherheit

Grundlage sind die OWASP Top 10 und die ASVS. Zu jeder Kategorie wird festgehalten, was geprüft wurde, mit welchem Test und mit welchem Ergebnis. „Nicht betroffen“ braucht eine Begründung.

### Injection

| ID | Prüfpunkt |
|---|---|
| R-30 | **Header:** Zeilenumbrüche und Steuerzeichen in Headern, Cookies, Links, `Location` und SSE-Feldern |
| R-31 | **Request-Grenzen:** Request Smuggling über `Content-Length` und `Transfer-Encoding`, je Transport |
| R-32 | **Pfade:** Path Traversal, doppelte Kodierung, Matrix-Parameter, mehrdeutige Pfade |
| R-33 | **Logs:** Werte von außen können keine Logzeilen fälschen |
| R-34 | **LDAP-Filter:** Werte von außen gelangen nie in einen OSGi-Filter |
| R-35 | **XML und JSON:** externe Entitäten, tiefe Verschachtelung, doppelte Schlüssel, sehr große Zahlen |
| R-36 | **Klassen:** kein Laden von Klassen und keine Reflection mit Namen von außen, keine Java-Serialisierung |
| R-37 | **Reguläre Ausdrücke:** keine langen Laufzeiten durch Eingaben, auch nicht bei Pfad-Templates der Anwendung |

### Ressourcen, die ein Angreifer belegen kann

| ID | Prüfpunkt |
|---|---|
| R-40 | Keine Größe von außen bestimmt ungeprüft eine Allokation: `Content-Length`, Zahl der Header, Parameter und Multipart-Teile |
| R-41 | Kein Cache und keine Map wächst mit Werten von außen |
| R-42 | Langsame und abgebrochene Requests, offene Event-Streams und ausgesetzte Antworten sind begrenzt und werden freigegeben |
| R-43 | Hash-Kollisionen, komprimierte Bodies, viele kleine Chunks |
| R-44 | Überlast endet mit einem schnellen 503, danach arbeitet der Server normal weiter |
| R-45 | Der Client begrenzt, was ein fremder Server ihm schicken kann |

### Übrige Kategorien der OWASP Top 10

| ID | Prüfpunkt |
|---|---|
| R-50 | Zugriffskontrolle: keine Anwendung ist ohne ihre Filter erreichbar, auch nicht für einen Moment beim Umbau |
| R-51 | Kryptografie: TLS-Voreinstellungen, Prüfung von Zertifikat und Hostname in allen vier Client-Transporten |
| R-52 | Voreinstellungen: jede unsichere Einstellung muss bewusst gesetzt werden und ist dokumentiert |
| R-53 | Lieferkette: Abhängigkeiten, SBOM, CI-Rechte, Signaturen, eingebettete Bibliotheken in `client.apache` |
| R-54 | Fehlerbehandlung: nach außen keine Einzelheiten, im Log keine Geheimnisse und keine personenbezogenen Daten |
| R-55 | SSRF: Redirects, Proxy, Adressen aus Antworten |

## 6. Lasttests

Der vorhandene Vergleich in `performance/` wird zu einem eigenen Testaufbau erweitert. Er läuft mit einem Befehl, in Containern mit begrenztem Speicher und wenigen Prozessoren, und vergleicht SJRWS mit dem Whiteboard auf Basis von Jersey. Beide bekommen dieselbe Anwendung, dieselben JVM-Optionen und dieselbe Last.

| ID | Szenario | Gemessen wird |
|---|---|---|
| L-1 | Viele Resources: 10, 100, 1.000 und 5.000 Services registrieren | Zeit bis alle erreichbar sind, Speicher je Resource, Zahl der Umbauten |
| L-2 | Viele Requests: steigende Zahl paralleler Clients bis über die Grenze | Durchsatz, Latenz (p50, p99, Maximum), Fehler, Threads |
| L-3 | Viele Resources und viele Requests zugleich | Einfluss der Zahl der Resources auf die Latenz |
| L-4 | Services kommen und gehen unter Last | Fehler, Latenz während des Umbaus, offene Services am Ende |
| L-5 | Knappe Ressourcen: kleiner Heap, halber Prozessor, begrenzter `ExecutorService` | kleinste Einstellung, mit der es stabil läuft |
| L-6 | Dauerlauf | Heap, Threads, offene Dateien und Verbindungen am Anfang und am Ende |
| L-7 | Angriffe: langsame Clients, abgebrochene Requests, große Header, Überlast | Erreichbarkeit für andere Clients, Erholung danach |
| L-8 | Client-Transporte im Vergleich: JDK, Apache, Jetty, Netty | Speicher, Threads, Durchsatz |

Regeln für die Messung:

- Der Lastgenerator läuft getrennt vom Server, mit fest zugeteilten Prozessoren.
- Jede Messung läuft nach dem Aufwärmen mindestens dreimal, angegeben werden Median und Streuung.
- Kann Jersey ein Szenario nicht ausführen, steht das im Ergebnis. Es zählt nicht als Vorteil in Zahlen.
- Kurze Fassungen von L-1 bis L-4 laufen als Test in der CI und prüfen nur Fehler und Lecks, keine Zeiten.

## 7. Schnittstellen und OSGi

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-60 | Exportiert ist nur, was andere brauchen. Nichts Internes steckt in Signaturen der API | Liste aller exportierten Pakete, je Paket mit Begründung |
| R-61 | Paketversionen folgen Semantic Versioning, `@ProviderType` und `@ConsumerType` stimmen | Baselining mit bnd, ab dem ersten Release im Build |
| R-62 | Manifeste: keine zu engen oder zu weiten Import-Bereiche, keine optionalen Importe, ohne die etwas erst zur Laufzeit scheitert | Durchsicht aller Manifeste, Start mit der kleinsten Menge an Bundles |
| R-63 | Jedes Bundle lässt sich zur Laufzeit stoppen, aktualisieren und neu starten, ohne Reste und ohne Neustart der anderen | Test für jedes Bundle, auch mit laufenden Requests |
| R-64 | Mehrere Whiteboards und mehrere Transporte in einem Framework stören sich nicht | Test |
| R-65 | Läuft auch in anderen Umgebungen: Equinox, Concierge falls Java 25 möglich ist, GraalVM nur als Notiz | Eigene Tests auf Equinox |

## 8. Verhalten nach Spezifikation

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-70 | Jede Aussage „muss“ in Kapitel 151 ist umgesetzt oder als Abweichung dokumentiert | Liste mit Abschnitt, Code und Test |
| R-71 | Ausgeschlossene TCK-Tests: für jede Gruppe steht fest, ob sie fachlich entfällt oder eine Lücke ist | Einzelprüfung, das Ergebnis steht in der Dokumentation |
| R-72 | Das REST-TCK läuft auch für den Servlet-Transport und für alle Client-Transporte | Läufe in der CI |
| R-73 | HTTP nach RFC 9110 und 9112: bedingte Requests, `HEAD`, `OPTIONS`, 1xx, `Expect`, Zeichensätze, Verbindungsende | Eigene Tests auf Socket-Ebene, je Transport gleich |
| R-74 | Alle Transporte verhalten sich gleich. Unterschiede sind dokumentiert | dieselben Tests für alle, Tabelle der Unterschiede |

## 9. Qualität der Tests

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-80 | Die Tests finden Fehler: absichtlich eingebaute Fehler lassen sie scheitern | Mutationstests mit PIT für `common` und `server` |
| R-81 | Abdeckung der Zweige, besonders der Fehlerfälle. Lücken sind begründet | JaCoCo |
| R-82 | Keine wackeligen Tests, keine festen Wartezeiten, wo man auf ein Ereignis warten kann | 50 Wiederholungen, auch auf einem ausgelasteten Rechner |
| R-83 | Eingaben, an die niemand gedacht hat | Fuzzing für Pfade, Header, Multipart, Media Types und JSON, mit Jazzer |
| R-84 | Unabhängige Werkzeuge gegen den laufenden Server | OWASP ZAP und testssl.sh, nur gegen den eigenen Testserver |

## 10. Betrieb

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-90 | Logs: richtige Level, keine Flut bei Angriffen oder Dauerfehlern | Lasttest mit fehlerhaften Requests, Zahl der Zeilen |
| R-91 | Ausfälle: voller Speicher, keine freien Dateien, belegter Port, abgelaufenes Zertifikat, volle Platte bei Multipart | je Fall ein Test, danach arbeitet der Server weiter oder meldet klar den Grund |
| R-92 | TLS-Zertifikat erneuern, ohne neu zu starten | Test mit geänderter Konfiguration |
| R-93 | Beobachtbarkeit: Zahl der Requests, Ablehnungen und belegten Plätze ist auslesbar, ohne neue Abhängigkeit | Entscheidung, ob das nötig ist |
| R-94 | Messung auf einem **echten Raspberry Pi**, nicht nur in Containern | L-1 bis L-6 auf ARM64 |

## 11. Formales

| ID | Prüfpunkt | Woran man es prüft |
|---|---|---|
| R-100 | Lizenzen: Header in jeder Datei, `LICENSE` und `NOTICE`, Lizenzen aller Abhängigkeiten verträglich mit der EPL-2.0 | Eclipse Dash License Tool |
| R-101 | Herkunft: übernommener Code nennt Quelle, Autoren und Lizenz. Nichts ist unbemerkt aus Jersey, RESTEasy oder der Spezifikation kopiert | Durchsicht, besonders des Codec-Moduls und der eingebetteten OSGi-Pakete |
| R-102 | Namen: Pakete und Bundles heißen seit dem 28.12.2026 `org.gecko.sjrws.*`, damit ein Release ohne die Eclipse Foundation möglich ist (vorher `org.eclipse.osgitech.sjrws.*`). Das Projekt soll möglicherweise später ein Eclipse-Projekt werden. „Kompatibel“ und „konform“ werden nur zulässig benutzt | Durchsicht der Dokumentation. Vorbereitung auf ein Eclipse-Projekt: Header, `NOTICE`, geprüfte Abhängigkeiten, Herkunft jedes Beitrags |
| R-103 | Release: POM-Angaben für Maven Central, Signaturen, Quellen, Javadoc, wiederholbarer Build, keine SNAPSHOT-Abhängigkeiten | Probelauf ohne Veröffentlichung |
| R-104 | `SECURITY.md`, `CONTRIBUTING.md`, Changelog, Regeln für unterstützte Versionen | Durchsicht |
| R-105 | Dokumentation: jedes Beispiel kompiliert und läuft, jede Einstellung ist beschrieben, jeder beschriebene Wert existiert im Code | Beispiele als Test, Abgleich der Namen per Skript |
| R-106 | Javadoc der öffentlichen API ist vollständig und stimmt mit dem Verhalten überein | Javadoc-Prüfung im Build |
| R-107 | Datenschutz: welche personenbezogenen Daten verarbeitet werden, wo und wie lange | kurze Übersicht in der Dokumentation |
| R-108 | EU Cyber Resilience Act: Meldeweg, SBOM, Pflege von Sicherheitslücken. Welche Pflichten gelten, klärt der Projektverantwortliche | Durchsicht |

## 12. Zweite Meinung

Der Code und das Review stammen sonst aus derselben Hand. Deshalb prüft mindestens eine unabhängige Stelle die Abschnitte 3 bis 5: ein anderes Modell ohne Kenntnis der bisherigen Begründungen, und ein Mensch für die Architektur und alle Befunde der Schwere „hoch“.

## 13. Ergebnisse

Stand 26.12.2026, nach der ersten Durchsicht und den Korrekturen: 94 Befunde, davon 21 hoch, 38 mittel und 35 niedrig. Alle 94 sind behoben oder bewertet. Die Spalte „Behoben mit“ nennt die Commits auf dem Branch `fix/review`, die Spalte „Test“ den Test, der den Fehler vorher gezeigt hat. Ein Test ohne Klassennamen steht in der Klasse des davor genannten.

Die Durchsicht haben fünf unabhängige Reviewer ohne Kenntnis der bisherigen Begründungen gemacht, je einer für die Server-Transporte (A), den Client (B), den gemeinsamen Kern mit JSON (C), den Server-Kern (D) und das OSGi-Whiteboard (E). Der formale Teil (F) kam dazu. Fast alle Befunde der Schwere „hoch“ sind durch ein Experiment belegt.

Schwere: **hoch** (Sicherheitslücke, Leck, Race Condition, falsches Ergebnis), **mittel** (unnötiger Verbrauch, irreführende Meldung), **niedrig** (Lesbarkeit).

| Befund | Prüfpunkt | Schwere | Stelle | Beschreibung | Behoben mit | Test |
|---|---|---|---|---|---|---|
| A1 | R-42, R-44 | hoch | `server.jdk` `JdkTransport.configure` | Kein Schreib-Timeout: Ein Client, der nicht mehr liest, hält einen Request-Platz für immer. 64 solche Verbindungen legen den Server lahm | `09621cf`, `020635a` | `TransportTest#clientWhichDoesNotReadIsDisconnected` |
| A2 | R-42 | hoch | `server.netty` `NettyExchange.close` | Bei `Connection: close` bleibt die Verbindung für immer offen, wenn der Client den Rest der Antwort nicht abholt | `8c832ce` | `TransportTest#unsentEndOfAResponseDoesNotKeepTheConnection` |
| A3 | R-42, R-44 | hoch | `server.jetty` `JettyTransport` | `sjrws.request.timeout` wird ignoriert: langsame Header und Bodies ohne Grenze, die Doku stimmt für Jetty nicht | `a5c5166` | `TransportTest#slowRequestsAreEnded` |
| A4 | R-31 | hoch | `server.netty` `Connections`, `Router.reject` | Request mit `Content-Length` und `Transfer-Encoding` bekommt 400, die Verbindung bleibt aber offen und die folgenden Bytes laufen als nächster Request (Request Smuggling) | `8c832ce` | `TransportTest#ambiguousLengthClosesTheConnection` |
| A5 | R-40, R-52 | hoch | `server.jdk` `JdkTransport.configure` | Falsche System-Property: `sjrws.max.header.size` wirkt beim JDK-Transport nicht, stattdessen wird eine Grenze für HTTP-Clients der ganzen JVM verkleinert | `09621cf` | `TransportTest#headersOverTheLimitAreRejected` |
| A6 | R-63, R-64 | mittel | `server.jdk` `JdkTransport.configure` | Grenzen sind System-Properties der JVM und werden nur einmal gelesen: Änderungen der Konfiguration wirken nicht, ohne Meldung. Höchstens 100 Header, sonst Abbruch ohne Antwort | `09621cf`, `60a05e5` | ohne Test, die Warnung steht im Log der Tests |
| A7 | R-42, R-10 | mittel | `Exchange`, `RequestLimiter` | Ausgesetzte Antworten und Event-Streams zählen nicht zu `sjrws.max.requests`, es gibt keine Standardfrist, und ein gegangener Client wird nie bemerkt | `b130780` | `TransportTest#suspendedRequestsHaveALimitOfTheirOwn`, `#stopEndsSuspendedRequestsAndStreams`, `#clientWhichLeavesASuspendedRequest`, `#clientWhichLeavesAnEventStream`, `RequestProcessingTest#clientWhichIsGoneEndsASuspendedRequest`. Sofort bemerkt nur Netty einen Client, der geht; sonst endet der Request mit `sjrws.suspend.timeout` |
| A8 | R-73 | mittel | `server.netty` `NettyExchange` | HTTP/1.0-Clients bekommen `Transfer-Encoding: chunked` | `8c832ce` | `TransportTest#oldClientsGetNoChunks` |
| A9 | R-73 | mittel | `Exchange.commit`, `CommitStream` | `HEAD` auf eine Resource ohne bekannte Länge liefert `Content-Length: 0`, Jetty auch bei 304 | `662f2ab` | `TransportTest#headHasNoBodyAndNoWrongLength` |
| A10 | R-51, R-52 | mittel | `TlsOptions` | `client.auth` ohne Trust Store wird angenommen und vertraut dann allen öffentlichen Zertifizierungsstellen. Meldungen nennen weder Einstellung noch Datei | `8369b36` | `TlsOptionsTest#clientAuthenticationNeedsATrustStore`, `#messagesNameThePropertyButNotItsValue` |
| A11 | R-52 | mittel | `ServerOptions` | Schutz gegen DNS-Rebinding hängt an der Schreibweise: bei `Localhost` oder `127.0.0.2` ist die Host-Prüfung aus | `58c39c3` | `ServerOptionsTest#everyLoopbackAddressRestrictsTheHostHeader` |
| A12 | R-10 | mittel | `server.servlet` `RestServlet` | Das eigenständige Servlet hat kein `destroy()` | `930f9e4` | `RestServletTest#destroyEndsSuspendedRequests` |
| A13 | R-64, R-21 | mittel | `server.servlet` `ServletConnector`, `WhiteboardTransports` | Feste Servlet- und Kontextnamen kollidieren bei zwei Whiteboards, das Root-Servlet belegt `/*` im Standardkontext, Registrierung unter Lock, geänderte Endpunkte werden nicht übernommen | `930f9e4` | nur die vorhandenen OSGi-Tests mit `servlet.bndrun` |
| A14 | R-74 | niedrig | alle Transporte | Undokumentierte Unterschiede: `Date`-Header fehlt bei Netty, HTTP/1.1 ohne `Host`, `Expect`, Trailer, ungültige Chunk-Größe, kein schnelles 413 bei hängendem Body | `8c832ce` | + 60a05e5 `TransportTest#responsesHaveADate`, `#requestWithoutHostIsRejected` |
| A15 | R-54 | niedrig | `server.jdk` | Parser-Fehler beantwortet das JDK mit eigenen Seiten, die Java-Exceptions nennen | `60a05e5` | Doku `transport.md` |
| A16 | R-12 | niedrig | alle Transporte | Plattform-Threads der Transporte sind nicht begründet dokumentiert | `60a05e5` | Doku `transport.md` |
| A17 | R-20 | niedrig | `JdkTransport`, `JettyExchange`, `ServerOptions` | Stop wartet vor dem Schließen des Ports, `close()` und `abort()` ohne Schutz gegen doppelten Aufruf, Passwort bleibt als `String` in `properties()` | `020635a`, `09621cf`, `a5c5166`, `58c39c3` | `TransportTest#noNewRequestsWhileStopping`, `ServerOptionsTest#passwordsOfTheStoresAreNotKept` |
| B1 | R-30 | hoch | `InvocationImpl.send`, `client.jetty`, `client.apache` | HTTP-Methode und Header-Namen werden nicht geprüft: Mit Jetty und Apache lassen sich Zeilen in den Request einschleusen | `ef5911b` | `HostileServerTest#methodsAndHeaderNamesAreChecked` |
| B2 | R-10, R-20 | hoch | `InvocationImpl` (Pipe) | Uploads aus Streams brechen mit JDK und Jetty ab („Read end dead“), wenn der Server länger als etwa 1 s nicht liest | `ef5911b` | `HostileServerTest#stallingServerGetsTheWholeEntity` |
| B3 | R-22, R-14 | hoch | `InvocationImpl`, `JdkClientTransport` | Mit begrenztem `ExecutorService` der Anwendung hängen asynchrone Requests mit Stream für immer, beim JDK-Client auch ein einfaches asynchrones GET | `ef5911b` | `HostileServerTest#boundedExecutorOfTheApplication` |
| B4 | R-45, R-15 | hoch | `InvocationImpl`, `ResponseImpl`, `SseSource` | Keine Größengrenze und keine Gesamtfrist für Antworten: endloser Body führt zu `OutOfMemoryError` oder hält den Aufrufer fest | `ef5911b`, `d2d8cb1`, `8ba33ed`, `34eef82` | `HostileServerTest#endlessBody`, `#endlessBodyOfAnError`, `#slowBodyOfAnError`, `#totalTimeoutEndsADrippingBody`, `#eventSourceReportsAnEndlessError`, `#drippingBodyIsEndedByTheDataRate`, `#announcedLengthOverTheLimitIsRefusedAtOnce` |
| B5 | R-10 | hoch | `client.jdk` `JdkClientTransport` | Scheitert ein Request mit Stream, bleiben Schreib-Thread und Stream der Anwendung offen | `ef5911b` | `HostileServerTest#failedRequestClosesTheEntity` |
| B6 | R-23 | mittel | `InvocationImpl`, `ClientImpl`, `NamedClient` | Der Body wird nicht mehr mit den Extensions des Aufrufs gelesen: Verschwindet ein Reader oder ändert sich die Konfiguration nach den Headern, scheitert `readEntity`. Widerspricht der Doku | `ef5911b` | `HostileServerTest#responseKeepsWhatItsRequestUsed`, `#droppedResponseReleasesWhatItHolds` |
| B7 | R-10 | mittel | `TimeoutInputStream` | Jede teilweise gelesene, nie geschlossene Antwort hinterlässt für immer eine periodische Aufgabe, auch nach `Client.close()` | `ef5911b` | `HostileServerTest#unclosedResponsesLeaveNoTasks`, `#closingTheClientEndsABlockedRead` |
| B8 | R-7 | mittel | `SseSource` | Großer `Retry-After` lässt die Event-Quelle still sterben oder beliebig lange schlafen | `d2d8cb1` | `HostileServerTest#eventSourceSurvivesAnyRetryAfter` |
| B9 | R-74, R-31 | mittel | `client.apache`, `client.jdk` | Apache gibt eine unverlangte zweite Antwort an den nächsten Request weiter, JDK nimmt zwei verschiedene `Content-Length` an | `c3034d5`, `ef5911b` | `HostileServerTest#secondResponseIsNotUsedForTheNextRequest`, `#contradictingLengthsAreRejected` |
| B10 | R-41 | niedrig | `client.netty` `NettyConnector` | Die Map freier Verbindungen verliert nie einen Eintrag | `05b3ca7` | client.netty `NettyConnectorTest#serversWithoutConnectionAreForgotten` |
| B11 | R-7 | niedrig | `SseSource` | Geschlossener Client: unbehandelte Exception statt `onError`. Ersetzter Client: endlose Wiederholung | `d2d8cb1` | `HostileServerTest#eventSourceOfAClosedClientReportsIt` |
| B12 | R-7 | niedrig | Client-Transporte | Fehlermeldungen: bei Jetty seitenlang, bei Netty doppelt, keine nennt Abhilfe | `ef5911b`, `05b3ca7` | `HostileServerTest#failedRequestClosesTheEntity`, `#silentServerIsReportedAsTimeout` |
| B13 | R-7 | niedrig | `InvocationBuilder` | `async()` und `rx()` nach `close()` werfen `RejectedExecutionException` | `ef5911b` | `HostileServerTest#asynchronousInvokersOfAClosedClient` |
| C1 | R-35 | hoch | `json.nano` `NanoJsonProvider` | Eine JSON-Zahl mit 1 Million Ziffern kostet etwa 20 s Rechenzeit, innerhalb der Standardgrenze von 1 MiB | `4bdf858` | `NanoJsonTest#longNumbersAreRejectedBeforeTheyAreConverted` |
| C2 | R-30 | hoch | `HeaderDelegates` (Set-Cookie) | Anführungszeichen verhindern das Einschleusen von Cookie-Attributen nicht, Namen werden nicht geprüft | `ee2d9cb` | `HeaderTest#cookiesCannotAddAttributes` |
| C3 | falsches Ergebnis | hoch | `HeaderUtil.split` | Die Behandlung von `<…>` für `Link` gilt für alle Header: Ein `<` in einem Cookie versteckt alle folgenden | `ee2d9cb` | `HeaderTest#angleBracketsOnlyCountInLinks` |
| C4 | falsches Ergebnis | hoch | `HeaderDelegates.parseCookies` | Kommas werden auch in Werten in Anführungszeichen ersetzt, ohne Anführungszeichen geht der Rest verloren | `ee2d9cb` | `HeaderTest#cookiesAreSeparatedBySemicolonsOnly` |
| C5 | R-10, R-91 | mittel | `BasicProviders.store` | Temporäre Dateien für `File` und `Path` werden nie gelöscht | `15ac5f8` | `ServerTest#temporaryFileOfAnEntityIsDeletedWithTheRequest`, `EntityTest#temporaryFilesAreDeletedAtTheEndOfTheRequest`, `EntityTest#temporaryFileBelongsToTheCallerWithoutARequest` (MessageBodies.read(..., Consumer<Runnable> atEnd)) |
| C6 | R-7 | mittel | `json.b` beide Provider | Zu großer Body ergibt 400 statt 413 | `b34ddaa` | `JsonBindingTest#statusOfTheStreamIsKept` |
| C7 | falsches Ergebnis | mittel | `json.nano` `NanoJsonProvider` | Nimmt `List<Long>` und ähnliche Typen an, liefert aber andere Elemente: 500 statt 400 | `4bdf858` | `NanoJsonTest#elementsHaveTheDeclaredClass`, `#elementsOfAnotherClassAreTheFaultOfTheClient` |
| C8 | R-90, R-33 | mittel | `XmlSourceProvider` | Fehlerhaftes XML schreibt je Request nach `System.err`. `StreamSource` reicht ungeprüfte Bytes weiter, anders als der Kommentar sagt | `63d521d` | `EntityTest#xmlIsRejectedWithoutOutput` |
| C9 | Robustheit | mittel | `HeaderDelegates.parseNewCookie` | Ein ungewöhnliches `Set-Cookie` lässt `Response.getCookies()` für alle Cookies scheitern | `ee2d9cb` | `HeaderTest#unusualSetCookieHeadersAreRead` |
| C10 | R-10, R-63 | mittel | `json.b` statische Halter | JSON-B und JSON-P hängen statisch am Bundle: Ein Fehler beim ersten Zugriff bleibt bis zum Neustart, alte Implementierungen bleiben erreichbar | `b34ddaa` | `JsonBindingTest#implementationIsSearchedAgainAfterAFailureAndAfterRelease` |
| C11 | R-2 | mittel | `ProviderRegistry.candidates` und andere | Auswahl der Provider wird für jede Entity neu berechnet, Formatter, Parser-Factories und reguläre Ausdrücke entstehen je Aufruf | `d3643b9` | `EntityTest#orderOfTheProvidersIsRememberedWithALimit` |
| C12 | falsches Ergebnis | niedrig | `Variants` | `q=0` für eine Sprache wird von einem kürzeren Präfix überstimmt | `ee2d9cb` | `HeaderTest#longestLanguageRangeDecides` |
| C13 | falsches Ergebnis | niedrig | `MessageHeaders.weighted`, `MediaTypes.quality` | `q` wird nur als erster Parameter in Kleinbuchstaben erkannt, ungültige Werte werden angenommen | `ee2d9cb` | `HeaderTest#weights` |
| C14 | RFC | niedrig | `HeaderDelegates` Datum und Entity-Tag | Zweistellige Jahre, unquotierte Tags, Jahre über 9999 | `ee2d9cb` | `HeaderTest#dates`, `#entityTags` |
| C15 | Robustheit | niedrig | `LinkImpl` | Link-Parameter ohne Wert lässt die ganze Antwort scheitern | `ee2d9cb`, `b3c01ec` | `HeaderTest#links` |
| C16 | falsches Ergebnis | niedrig | `UriBuilderImpl` | Zeichen aus dem privaten Unicode-Bereich werden mit Template-Platzhaltern verwechselt | `2c0deb4` | `UriTest#privateCharactersAreNoTemplates` |
| C17 | R-5 | niedrig | `MultipartFormat` | `toLowerCase()` ohne Locale, Content-Type eines Teils ungeprüft, fremder Stream nicht geschlossen | `2c0deb4` | `EntityTest#multipartDoesNotDependOnTheLanguageOfTheSystem`, `#partsOfOtherImplementations` |
| C18 | R-20 | niedrig | `WhiteboardService.type` | Mögliche `NullPointerException`, wenn ein Service beim ersten Zugriff verschwindet | `345c0e2` | same test as E8 |
| C19 | R-7 | niedrig | `TlsOptions`, `BasicProviders`, `XmlSourceProvider` | Kleinere Meldungen und Fehlerpfade: unbekannter Zeichensatz wird still zu UTF-8, `Boolean` aus `yes` wird `false` | `8369b36`, `cea5449`, `63d521d` | `TlsOptionsTest#messagesNameThePropertyButNotItsValue`, `EntityTest#unknownCharsetIsNotAnnounced`, `#booleanEntityIsTrueOrFalse` |
| D1 | R-50 | hoch | `server` `ResourceClass` | Name-Binding an der implementierenden Methode oder an der Oberklasse geht verloren: Der gebundene Filter läuft nicht | `8668412`, `ad4b2d3` | `RequestProcessingTest#nameBindingOfTheImplementingMethodIsUsed`, `RequestProcessingTest#nameBindingOfSuperclassAndInterfaceIsUsed` |
| D2 | R-10 | hoch | `ApplicationHandler.release`, `AsyncResponseImpl` | Ein `ConnectionCallback`, der wirft, verhindert die Freigabe: Der Request bleibt für immer belegt | `ad4b2d3` | `RequestProcessingTest#failingCallbacksDoNotLeakTheRequest` |
| D3 | R-20, R-7 | hoch | `ApplicationHandler`, `EventSink` | Erstes SSE-Ereignis aus einem anderen Thread: Response-Filter laufen ohne Request-Kontext, der Stream bricht ohne Logzeile ab | `ad4b2d3` | `RequestProcessingTest#eventFromAnotherThreadPassesTheResponseFilters` |
| D4 | R-7 | mittel | `EventSink` | Fehler beim Schreiben eines Ereignisses beenden den Stream ohne Logzeile | `ad4b2d3` | `RequestProcessingTest#failureWhichEndsAnEventStreamIsLogged` |
| D5 | R-7 | mittel | `Parameters`, `ApplicationHandler` | Parametertyp ohne Konverter wird beim Einrichten angenommen und ergibt später ein 500 ohne Logzeile | `dd45daa`, `ad4b2d3` | `RequestProcessingTest#parameterWithoutConverterIsReportedAtSetUpAndFailsItsRequests`, `RequestProcessingTest#errorOfTheFrameworkHasAnIdInTheLog` |
| D6 | R-7 | mittel | `ApplicationHandler` | Exception nach `resume()` in einer `@Suspended`-Methode verschwindet spurlos | `ad4b2d3` | `RequestProcessingTest#failureAfterResumeIsLogged` |
| D7 | R-40, R-43 | mittel | `RequestMatcher` | Aushandlung des Media Types ist quadratisch in der Zahl der `Accept`-Einträge: Ein Header von 32 KB kostet rund 0,4 s Rechenzeit | `46aa289`, `ad4b2d3` | `RequestProcessingTest#acceptHeaderIsLimitedAndParsedOnce` |
| D8 | R-20 | mittel | `Injector`, `AsyncResponseImpl` | `@Context`-Werte sind immer Stellvertreter und scheitern in Threads der Anwendung und im `TimeoutHandler`. Nicht dokumentiert | `ce3ec6c`, `ad4b2d3` | `RequestProcessingTest#contextParameterWorksInAThreadOfTheApplication`, `RequestProcessingTest#timeoutHandlerCanUseTheContext` |
| D9 | R-20, R-10 | mittel | `AsyncResponseImpl` | Callback-Listen sind nicht für mehrere Threads geeignet: verpasster Callback oder Leck wie bei D2 | `ad4b2d3` | `RequestProcessingTest#failingCallbacksDoNotLeakTheRequest` (das Rennen selbst hat keinen Test) |
| D10 | R-42 | mittel | `RequestLimiter`, `AsyncResponseImpl` | wie A7, aus Sicht des Kerns | `b130780` | wie A7, dazu `RequestProcessingTest#suspendedRequestWithoutTimeoutGetsTheOneOfTheServer`, `#timeoutOfTheApplicationHasPrecedence` |
| D11 | R-22 | niedrig | `EventSink` | Ereignis nach Ende des Sinks wird nie abgeschlossen | `ad4b2d3` | `RequestProcessingTest#eventSentWhileTheSinkClosesIsCompleted` |
| D12 | Spezifikation | niedrig | `Injector`, `ApplicationHandler` | `@PostConstruct` und `@PreDestroy` werden nie aufgerufen, nicht dokumentiert | `ce3ec6c`, `ad4b2d3` | `RequestProcessingTest#lifecycleCallbacksOfARequestInstance`, `RequestProcessingTest#lifecycleCallbacksOfAProvider` |
| D13 | R-2 | niedrig | `ApplicationHandler` | `applicationPath` wird je Request ermittelt | `ad4b2d3`, `8d6c274` | `RequestProcessingTest#matchedTemplateStartsWithThePathOfTheApplication` |
| D14 | R-52 | niedrig | `ApplicationHandler` | 400 bei ungültiger URI ohne Sicherheits-Header | `ad4b2d3` | `RequestProcessingTest#invalidUriIsRejectedLikeEveryInvalidRequest` |
| D15 | R-7 | niedrig | `Router` | Unerwartete `RuntimeException` wird auf DEBUG als „abgebrochen“ geloggt | `ad4b2d3` | `RequestProcessingTest#failureOutsideOfTheApplicationIsLoggedAsError`, `RequestProcessingTest#failingIdleCallbackDoesNotHitTheLastRequest` |
| D16 | R-10, R-21 | niedrig | `ServerRequest` | `onRelease()` ohne Prüfung auf Abschluss, fremder Code unter dem Request-Lock | `ad4b2d3` | `RequestProcessingTest#leaseIsAcquiredWithoutLockAndReleaseAfterTheEndRunsAtOnce` |
| D17 | R-7 | niedrig | `ApplicationHandler` | `toCompletableFuture()` kann bei eigenen `CompletionStage` werfen | `ad4b2d3` | `RequestProcessingTest#stageWhichIsNoCompletableFuture` |
| D18 | R-20 | niedrig | `ApplicationHandler` | Gemeinsame Singletons werden erst beim ersten Request injiziert, möglicherweise parallel | `ad4b2d3` | `RequestProcessingTest#sharedInstanceIsInjectedOnce` |
| E1 | R-7, R-23 | hoch | `whiteboard` `Whiteboard.fail`, `Deployment.build` | Eine fehlerhafte Extension für die Standard-Anwendung lässt jedes Update scheitern: Das Whiteboard friert ein. Bei benannten Anwendungen wird der falsche Schuldige gemeldet | `345c0e2` | `WhiteboardTest#brokenExtensionOnlyFailsItself`, `#brokenExtensionOfTheDefaultApplicationDoesNotStopTheWhiteboard` |
| E2 | R-10 | hoch | `Whiteboard.deploy` | Scheitert ein Update, werden bereits erzeugte Deployments nie abgebaut: Services werden nie zurückgegeben, bei jedem Ereignis erneut | `345c0e2` | `WhiteboardTest#brokenExtensionLeavesNoServiceInUse` |
| E3 | R-70 | hoch | `Whiteboard.getRuntimeDTO` | Wirft im `REGISTERED`-Ereignis des Runtime-Service und während eines Server-Neustarts | `345c0e2` | `WhiteboardTest#runtimeCanBeReadWhileItIsRegistered` |
| E4 | R-50 | mittel | `Selection` | Ein Filter, der seinen Namen an einen anderen Service verliert, fällt aus, ohne dass die Anwendung gesperrt wird | `607f295` | `WhiteboardTest#filterWhichLosesItsNameLocksItsApplication` |
| E5 | R-50 | mittel | `Whiteboard` (erster Start) | Extensions, die das Whiteboard über Framework-Properties auswählen, fehlen für ein Update, während der Server schon antwortet | `345c0e2` | `WhiteboardTest#nothingIsReachableBeforeAllPropertiesOfTheRuntimeAreKnown` |
| E6 | R-21, R-63 | mittel | `Whiteboard.unbindService` | Stoppen mit einem hängenden Request dauert (2 + Zahl der Services) × Frist, im Test 40 s | `018d652` | `ConfigurationTest#stoppingDoesNotWaitForEachService` |
| E7 | R-11, R-2 | mittel | `WhiteboardService.type` | Services außerhalb eines Deployments werden bei jedem Update geholt und zurückgegeben | `345c0e2` | `WhiteboardTest#serviceWithoutApplicationIsNotObtainedAgain` |
| E8 | R-20 | mittel | `Whiteboard`, `Selection` | Anwendung verschwindet während eines Updates: `NullPointerException`, der Durchlauf geht verloren | `345c0e2` | `WhiteboardTest#applicationCanGoWhileTheWhiteboardWorks` |
| E9 | R-11, R-3 | mittel | `Whiteboard`, `Settings` | Jede Konfigurationsänderung startet den Server neu, auch wenn sie nur den Runtime-Service betrifft | `345c0e2` | `ConfigurationTest#propertiesForTheRuntimeDoNotRestartTheServer` |
| E10 | R-7, R-91 | mittel | `Whiteboard` (Serverstart) | Belegter Port: kein neuer Versuch bis zum nächsten Ereignis, die Meldung nennt weder Folge noch Abhilfe | `345c0e2` | `ConfigurationTest#serverStartsAsSoonAsThePortIsFree` |
| E11 | R-7 | niedrig | `Whiteboard` | Fehler, die einer Anwendung zugeschrieben wurden, bleiben nach Entfernen der Ursache bestehen | `345c0e2` | `WhiteboardTest#failureIsForgottenWhenItsCauseIsGone` |
| E12 | R-2 | niedrig | `inject` `ServiceInjection` | Service wird je Request geholt und zurückgegeben, bei verzögerten DS-Komponenten je Request eine Aktivierung | `f079581` | Verhalten bleibt, Kosten und Abhilfe stehen in `inject.md` |
| E13 | R-7 | niedrig | `Injector` | Meldung zu `@Inject Optional<X>` in gemeinsamen Providern erklärt die Ursache nicht | `ce3ec6c` | `7eabd87` optionalInASharedComponentIsExplained |
| E14 | R-21 | niedrig | `server.servlet` | wie A13, Registrierung unter Lock | `930f9e4` | nur die vorhandenen OSGi-Tests mit `servlet.bndrun` |
| E15 | R-21 | niedrig | `ServerRequest` | wie D16 | `ad4b2d3` | leaseIsAcquiredWithoutLockAndReleaseAfterTheEndRunsAtOnce |
| E16 | R-70 | niedrig | `Selection` | Filter gegen Runtime-Properties unterscheiden Groß- und Kleinschreibung der Schlüssel | `b4bba0c` | `WhiteboardTest#filtersIgnoreTheCaseOfPropertyNames` |
| E17 | R-70 | niedrig | `Selection` | Ein fehlgeschlagener Service namens `.default` unterdrückt die Standard-Anwendung | `f079581` | kein Fehler: Kapitel 151 legt den Fall nicht fest. Verhalten in `osgi.md` beschrieben |
| E18 | R-62 | niedrig | Manifest `whiteboard` | `uses:` nennt Pakete, die das Bundle nicht importiert | `9be24b2` | im Manifest des Bundles geprüft |
| F1 | R-100 | mittel | Bundles `whiteboard`, `client` | Enthalten Klassen unter Apache-2.0 ohne Lizenztext im JAR | `998fe2d` | JARs geprüft: `META-INF/LICENSE-Apache-2.0.txt` und `NOTICE.md` in `whiteboard`, `client`, `client.apache` |
| F2 | R-60 | mittel | Pakete `sjrws.common`, `sjrws.server` | Interna sind als API 1.0.0 exportiert, ohne Kennzeichnung | `998fe2d` | Manifest geprüft: `x-internal:=true` |
| F3 | R-53 | mittel | GitHub Code Scanning | 6 offene CodeQL-Meldungen sind unbewertet, 2 davon Log-Injection im Codec-Modul | bewertet, keine Änderung | alle 6 sind Fehlalarme: Der geloggte Typ ist ein geparster Media Type ohne Steuerzeichen, die Zähler und Indizes sind durch `sjrws.max.requests` und die Größe des Bodys begrenzt, die Prüfung des `Host`-Headers ist keine Anmeldung. Eine siebte Meldung derselben Art kam mit der Ablehnung von Requests ohne `Host`-Header dazu (`Router.check`): Der Zweig lehnt ab, er gibt nichts frei. Zum Schließen auf GitHub: Sache des Maintainers |
| F4 | R-53 | niedrig | Dependabot | Meldung zu `commons-httpclient` 3, nur Testabhängigkeit des TCK | bewertet, keine Änderung | nur im Test-Classpath des TCK, wird nicht ausgeliefert. Meldung auf GitHub schließen: Sache des Maintainers |
| F5 | R-104 | mittel | Repository | `SECURITY.md`, `CONTRIBUTING.md`, Changelog fehlen. Private Meldung von Lücken, Secret Scanning und Push Protection sind aus | `7e387cc` | Dateien angelegt. Offen für den Maintainer: private Meldung von Lücken, Secret Scanning und Push Protection einschalten |
| F6 | R-105 | niedrig | Doku | `sjrws.netty.threads` ist nicht beschrieben | `998fe2d` | Doku `konfiguration.md` |
| F7 | R-62 | niedrig | Doku | Nicht genannt: `client.apache` braucht `slf4j`, `client.jetty` das Jetty-Compression-Bundle | `998fe2d` | Doku `konfiguration.md` |
| F8 | R-13 | hoch | `ressourcen.md` | Der Durchsatz-Vergleich mit Jersey gilt nur für kleine Container mit den Voreinstellungen der JVM (dort Faktor 12). Mit fest zugeteilten Kernen ohne Container ist es Faktor 1,5 bis 2. Die 96 MB gelten nicht auf dem Raspberry Pi 5 | `c1ce40c`, `dcdebb3` | Messung auf dem Raspberry Pi 5, Rohdaten in `performance/results/` |
| F9 | R-13 | mittel | `performance/launcher` | Lastgenerator braucht 8 MB je Verbindung und liefert bei wenig Heap falsche Zahlen ohne Fehler | `7e387cc` | Lauf mit `-Xmx64m` ohne Fehler |

### Noch nicht geprüft

- Abschnitt 6: Lasttests L-1 bis L-8, außer einer ersten Messung auf dem Raspberry Pi
- R-61 Baselining, R-65 Equinox, R-64 mehrere Whiteboards im Test
- R-72 REST-TCK für den Servlet-Transport
- Abschnitt 9: Mutationstests, Abdeckung, Fuzzing, OWASP ZAP und testssl.sh
- R-91 Ausfälle, R-92 Zertifikat erneuern, R-93 Beobachtbarkeit
- R-103 Probelauf eines Release, R-106 Javadoc, R-107 Datenschutz, R-108 Cyber Resilience Act
- Das Codec-Modul, der Client in einem laufenden Framework, der Servlet-Transport in einem echten HTTP Whiteboard
- Die Prüfung durch einen Menschen aus Abschnitt 12

Das Review ist abgeschlossen, wenn jeder Prüfpunkt ein Ergebnis hat, kein Befund der Schwere „hoch“ oder „mittel“ offen ist und alle Tests und TCKs grün sind.
