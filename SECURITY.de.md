# Sicherheit

[English](SECURITY.md)

## Eine Lücke melden

Bitte **kein öffentliches Issue** für Sicherheitslücken anlegen. Der Weg für vertrauliche Meldungen ist „Report a vulnerability“ im Reiter *Security* dieses Repositories (GitHub Private Vulnerability Reporting).

Hilfreich sind: betroffene Version und Bundles, Transport, Konfiguration, ein möglichst kleines Beispiel und die Auswirkung.

Was danach passiert:

- Eingangsbestätigung innerhalb von 5 Werktagen
- Bewertung und Rückmeldung, ob und wie die Lücke behoben wird
- Korrektur zuerst in `snapshot`, danach als Release. Die Veröffentlichung der Einzelheiten stimmen wir mit der meldenden Person ab

## Unterstützte Versionen

Solange es kein Release 1.0 gibt, wird nur der aktuelle Stand von `snapshot` und das jeweils letzte Release gepflegt.

## Was zum Projekt gehört

- alle Bundles `org.gecko.sjrws.*`
- die Voreinstellungen: Ein Server ohne weitere Konfiguration darf nicht unsicher sein, siehe `docs-site/docs/de/security.md`

Lücken in Abhängigkeiten (Jetty, Netty, Apache HttpComponents, JDK) bitte dort melden. Betrifft eine solche Lücke SJRWS in besonderer Weise, freuen wir uns trotzdem über einen Hinweis.

## Prüfungen im Projekt

Jeder Push läuft durch CodeQL, eine Prüfung der Abhängigkeiten und eine SBOM mit Trivy (`.github/workflows/security.yml`). Der Stand des Reviews steht in `docs/review.md`.
