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

## Was die Anwendung selbst tun muss

- Benutzer anmelden und Rechte prüfen
- einen Schutz gegen CSRF, falls Browser sich mit Cookies anmelden
- Eingaben fachlich prüfen
- hinter einem Reverse Proxy `sjrws.allowed.hosts` setzen. `X-Forwarded-*` wird ignoriert

## Sicherheitslücken melden

Bitte nicht als öffentliches Issue, sondern über „Report a vulnerability“ im [Repository](https://github.com/geckoprojects-org/sjrws/security).
