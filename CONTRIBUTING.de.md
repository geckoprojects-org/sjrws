# Mitarbeiten

[English](CONTRIBUTING.md)

Beiträge sind willkommen. Das Projekt steht unter der [Eclipse Public License 2.0](LICENSE).

## Ablauf

1. Für größere Änderungen zuerst ein Issue anlegen und den Ansatz abstimmen. Entscheidungen mit Alternativen stehen als Issues mit dem Label `decision` im Repository.
2. Einen Branch von `snapshot` anlegen und einen Pull Request gegen `snapshot` stellen. Direkte Pushes auf `snapshot` sind nicht vorgesehen.
3. Der Pull Request braucht eine grüne CI (Job `verify`: Build, eigene Tests, OSGi-TCK und Jakarta-REST-TCK).

## Regeln für Code

- Java 25, ein bnd-Workspace, den Gradle baut. Bauen und Testen: `./gradlew build`, siehe `README.md` und `docs-site/docs/de/tests.md`
- Zu jedem behobenen Fehler gehört ein Test, der ihn vorher zeigt
- Keine neue Abhängigkeit ohne Entscheidung. Ziel sind wenig Speicher, wenige Threads und wenige Bundles
- Sicher voreingestellt: Eine unsichere Einstellung muss bewusst gesetzt werden und ist dokumentiert
- Jede Fehlermeldung nennt Ursache, Folge und Abhilfe. Nach außen gehen keine Einzelheiten
- Importe statt voll qualifizierter Klassennamen, Kommentare auf Englisch, Dokumentation unter `docs-site/docs` auf Englisch und unter `docs-site/docs/de` auf Deutsch, beide Fassungen werden zusammen geändert
- Jede Datei trägt den Lizenz-Header (`.licenserc.yaml`), die CI prüft das

## Herkunft von Beiträgen

Mit einem Beitrag bestätigst du, dass du ihn unter der EPL-2.0 einbringen darfst. Übernommener Code braucht Quelle, Autoren und Lizenz und einen Eintrag in `NOTICE.md`. Das Projekt soll möglicherweise ein Eclipse-Projekt werden. Dann gelten zusätzlich das [Eclipse Contributor Agreement](https://www.eclipse.org/legal/eca/) und die Regeln der Eclipse Foundation.

## Sicherheitslücken

Bitte nicht als Issue oder Pull Request, sondern wie in [SECURITY.de.md](SECURITY.de.md) beschrieben.
