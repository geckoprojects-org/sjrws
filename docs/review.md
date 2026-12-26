# Review vor dem ersten Release

**Status: geplant, noch nicht begonnen.**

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
| R-102 | Namen: `org.eclipse` darf in Paketen verwendet werden (geklärt am 26.12.2026), das Projekt soll möglicherweise ein Eclipse-Projekt werden. „Kompatibel“ und „konform“ werden nur zulässig benutzt | Durchsicht der Dokumentation. Vorbereitung auf ein Eclipse-Projekt: Header, `NOTICE`, geprüfte Abhängigkeiten, Herkunft jedes Beitrags |
| R-103 | Release: POM-Angaben für Maven Central, Signaturen, Quellen, Javadoc, wiederholbarer Build, keine SNAPSHOT-Abhängigkeiten | Probelauf ohne Veröffentlichung |
| R-104 | `SECURITY.md`, `CONTRIBUTING.md`, Changelog, Regeln für unterstützte Versionen | Durchsicht |
| R-105 | Dokumentation: jedes Beispiel kompiliert und läuft, jede Einstellung ist beschrieben, jeder beschriebene Wert existiert im Code | Beispiele als Test, Abgleich der Namen per Skript |
| R-106 | Javadoc der öffentlichen API ist vollständig und stimmt mit dem Verhalten überein | Javadoc-Prüfung im Build |
| R-107 | Datenschutz: welche personenbezogenen Daten verarbeitet werden, wo und wie lange | kurze Übersicht in der Dokumentation |
| R-108 | EU Cyber Resilience Act: Meldeweg, SBOM, Pflege von Sicherheitslücken. Welche Pflichten gelten, klärt der Projektverantwortliche | Durchsicht |

## 12. Zweite Meinung

Der Code und das Review stammen sonst aus derselben Hand. Deshalb prüft mindestens eine unabhängige Stelle die Abschnitte 3 bis 5: ein anderes Modell ohne Kenntnis der bisherigen Begründungen, und ein Mensch für die Architektur und alle Befunde der Schwere „hoch“.

## 13. Ergebnisse

| Befund | Prüfpunkt | Schwere | Stelle | Behoben mit | Test |
|---|---|---|---|---|---|
| | | | | | |

Schwere: **hoch** (Sicherheitslücke, Leck, Race Condition, falsches Ergebnis), **mittel** (unnötiger Verbrauch, irreführende Meldung), **niedrig** (Lesbarkeit).

Das Review ist abgeschlossen, wenn jeder Prüfpunkt ein Ergebnis hat, kein Befund der Schwere „hoch“ oder „mittel“ offen ist und alle Tests und TCKs grün sind.
