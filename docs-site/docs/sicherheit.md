# Sicherheit

Die Voreinstellungen sind sicher, Unsicheres muss man bewusst einschalten. Grundlage sind die OWASP Top 10 und das REST Security Cheat Sheet.

| OWASP Top 10 | Was SJRWS tut |
|---|---|
| Broken Access Control | Der Server lauscht nur auf Loopback. Pfade werden vor der Auswahl der Resource geprüft und normalisiert, mehrdeutige werden mit 400 abgelehnt. Kein CORS. Ein Name Binding gilt auch, wenn es an der implementierenden Methode, an einer Oberklasse oder an einem Interface steht, damit ein Filter für die Anmeldung nie unbemerkt ausfällt. |
| Cryptographic Failures | TLS ab 1.2. Der Client prüft Zertifikat und Hostnamen immer. |
| Injection | Header-Namen und -Werte werden geprüft. XML ohne DTD und externe Entitäten. |
| Insecure Design | Grenzen für Body, Header, Requests, Verbindungen und Dauer des Empfangs. Überlast endet mit 503. Ein `Accept`-Header mit mehr als 32 Medientypen wird mit 400 abgelehnt. |
| Security Misconfiguration | Antworten bekommen `X-Content-Type-Options`, `Cache-Control: no-store`, `Content-Security-Policy`, `Referrer-Policy` und bei TLS `Strict-Transport-Security`, sofern die Anwendung nichts anderes setzt. Kein `Server`-Header. |
| Vulnerable Components | Wenige Abhängigkeiten. Die CI erstellt eine SBOM und sucht darin nach bekannten Schwachstellen. |
| Authentication Failures | Clients lassen sich über Zertifikate ausweisen. Mehr gehört in einen `ContainerRequestFilter` der Anwendung. |
| Software and Data Integrity | Keine Java-Serialisierung. Releases sind signiert, Actions der CI per SHA festgelegt. |
| Logging Failures | Fehler bekommen eine ID, die in Antwort und Log steht. Nicht im Log stehen Query, Header, Bodies und Client-Adressen. |
| Server-Side Request Forgery | Der Client folgt keinen Redirects. |

Fehlerantworten enthalten keine Stacktraces, Klassennamen oder Meldungen von Exceptions.

Dazu gehört im Einzelnen:

- **Cookies.** Name, Wert und Attribute werden beim Schreiben geprüft und nicht in Anführungszeichen gesetzt, denn Browser beenden einen Wert am ersten Semikolon. Der Name muss ein Token sein. Der Wert darf nur sichtbare ASCII-Zeichen ohne Anführungszeichen, Komma, Semikolon und Backslash enthalten, `Path`, `Domain` und `Comment` kein Semikolon und keine Steuerzeichen. Alles andere endet mit einer `IllegalArgumentException`, der Server antwortet dann mit 500. Werte von außen deshalb vorher kodieren, zum Beispiel mit Base64 oder Prozent-Kodierung.
- **Cookies lesen.** Im Header `Cookie` trennt nur das Semikolon, ein Komma gehört zum Wert. Bei `Set-Cookie` werden unbekannte oder ungültige Attribute ignoriert, `Expires` wird großzügig gelesen (RFC 6265). Ein fehlerhaftes Cookie oder ein fehlerhafter Link verdeckt die anderen nicht.
- **Entity-Tags.** Gelesen werden nur `"…"` und `W/"…"`. Ein Wert mit Anführungszeichen oder Steuerzeichen lässt sich nicht schreiben.
- **Gewichte.** `q` in `Accept`-Headern muss eine Zahl von 0 bis 1 sein, sonst ist die Antwort 400. Bei Sprachen entscheidet der längste passende Bereich: `en-gb;q=0, en` schließt britisches Englisch aus, und `en-US` wird nicht mit einer Variante `en` bedient.
- **XML.** Eine DTD führt bei `DOMSource`, `SAXSource` und `StreamSource` zu 400. Ein `StreamSource` wird dafür vorab einmal geprüft, weil die Anwendung ihn mit einem eigenen Parser liest. Fehlerhaftes XML wird nicht auf `System.err` ausgegeben.
- **Dateien.** Ein Parameter vom Typ `File` oder `Path` ist eine temporäre Datei, die nur der Benutzer des Prozesses lesen kann. Der Server löscht sie, sobald der Request abgeschlossen ist. Wer sie länger braucht, verschiebt sie vorher. Beim Client (`response.readEntity(File.class)`) und bei `EntityPart.getContent(File.class)` gehört die Datei der Anwendung, sie muss sie selbst löschen.
- **Zeichensatz.** Kennt Java den Zeichensatz einer Antwort nicht, wird UTF-8 geschrieben und im `Content-Type` auch so genannt. Ein Entity vom Typ `boolean` muss `true` oder `false` sein.

## Was die Anwendung selbst tun muss

- Benutzer anmelden und Rechte prüfen
- einen Schutz gegen CSRF, falls Browser sich mit Cookies anmelden
- Eingaben fachlich prüfen
- hinter einem Reverse Proxy `sjrws.allowed.hosts` setzen. `X-Forwarded-*` wird ignoriert

## Sicherheitslücken melden

Bitte nicht als öffentliches Issue, sondern über „Report a vulnerability“ im [Repository](https://github.com/geckoprojects-org/sjrws/security).
