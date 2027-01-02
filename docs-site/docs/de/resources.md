# Ressourcenverbrauch

## Vergleich mit dem Whiteboard auf Basis von Jersey

Beide Whiteboards laufen mit derselben Anwendung (20 Resources) auf Java 25. SJRWS nutzt den Transport `server.jdk`, das Gegenstück ist `org.eclipse.osgitech.rest.jetty` 1.2.3 mit Jersey 3.1.3 und Jetty 11. Gemessen am 26.12.2026 in zwei Umgebungen, jeweils dreimal, angegeben ist der Median:

- **Notebook:** x86-64, 16 Kerne, im Container mit `performance/run.sh`. Die Grenzen setzt podman.
- **Raspberry Pi 5:** 8 GB, Ubuntu 26.04, ohne Container mit `performance/device.sh`. Die Grenzen setzt systemd, der Server läuft auf zwei festen Kernen. Andere Dienste liefen auf dem Gerät nebenher.

Der Lastgenerator lief jeweils auf demselben Rechner. Die Rohdaten beider Messungen liegen in `performance/results/`.

Kurz gefasst: SJRWS braucht in beiden Umgebungen deutlich weniger Threads, Klassen und Speicher und startet schneller. Der Raspberry Pi braucht für dasselbe rund 40 bis 50 MB mehr Speicher als das Notebook. Wie groß der Abstand beim Durchsatz ist, hängt stark von der Umgebung ab, siehe unten.

**512 MB, 2 Prozessoren, Standardwerte der JVM**

| | Notebook SJRWS | Notebook Jersey | Pi 5 SJRWS | Pi 5 Jersey |
|---|---:|---:|---:|---:|
| Bundles, mit SCR und ConfigurationAdmin | 13 | 42 | 13 | 42 |
| Größe der Bundles | 1,4 MB | 10 MB | 1,4 MB | 10 MB |
| Geladene Klassen | 3589 | 5118 | 3579 | 5126 |
| Laufzeit der JVM bei der ersten Antwort | 0,7 s | 1,1 s | 1,6 s | 3,0 s |
| Speicher nach dem Start | 81 MB | 108 MB | 130 MB | 163 MB |
| Speicher nach der Last | 131 MB | 217 MB | 178 MB | 262 MB |
| Spitze unter Last, vom System gezählt | nicht gemessen | nicht gemessen | 158 MB | 256 MB |
| Heap nach der Last | 7 MB | 13 MB | 7 MB | 13 MB |
| Threads nach der Last | 21 | 217 | 21 | 217 |
| Requests je Sekunde, 32 Verbindungen | 69.200 | 5.600 | 3.900 | 1.200 |
| Requests je Sekunde, 200 Verbindungen | 63.000 | 13.300 | 8.300 | 1.100 |
| 99 % der Antworten bei 200 Verbindungen | 18,5 ms | 66,9 ms | 87 ms | 1.117 ms |

**128 MB, 1 Prozessor, Einstellungen wie unten**

| | Notebook SJRWS | Notebook Jersey | Pi 5 SJRWS | Pi 5 Jersey |
|---|---:|---:|---:|---:|
| Speicher nach dem Start | 72 MB | 91 MB | 118 MB | 146 MB |
| Spitze unter Last, vom System gezählt | nicht gemessen | nicht gemessen | 112 MB | über der Grenze |
| Requests je Sekunde, 32 Verbindungen | 22.200 | 4.500 | 4.200 | beendet |
| Requests je Sekunde, 200 Verbindungen | 20.400 | beendet | 4.000 | beendet |

„Beendet“ heißt: Der Server lief unter Last in die Speichergrenze, auf dem Pi in allen drei Runden. „Speicher“ ist der Wert, den der Prozess selbst meldet (RSS). Er enthält auch geteilte Dateien wie die Bibliotheken des JDK und kann deshalb über dem liegen, was das System der Grenze anrechnet.

**96 MB, halber Prozessor, Einstellungen wie unten, nur SJRWS**

| | Notebook | Pi 5 |
|---|---:|---:|
| Ergebnis | läuft fehlerfrei durch (ein Lauf) | in allen drei Runden unter Last beendet |
| Spitze unter Last, vom System gezählt | 95 MB (die Grenze entspricht 101 MB) | über der Grenze |
| Requests je Sekunde, 32 Verbindungen | 6.200 | |

**Auf dem Raspberry Pi 5 sind 128 MB die kleinste gemessene Grenze, und die Reserve ist klein.** Warum der Pi mehr Speicher braucht als das Notebook, ist noch nicht untersucht.

### Wie die Zahlen zu lesen sind

- **Der Abstand beim Durchsatz hängt von der Umgebung ab.** In einem Container mit 512 MB und 2 Prozessoren wählt die JVM von sich aus den seriellen Garbage Collector und 128 MB Heap. Jersey wird dort sehr langsam, SJRWS nicht. Auf dem Notebook ohne Container, mit derselben Prozessor-Grenze, erreichte Jersey in einem einzelnen Lauf rund 42.000 Requests je Sekunde und mit zwei fest zugeteilten Kernen rund 69.000, SJRWS 80.000 und 100.000. Der Faktor 12 aus der Tabelle gilt also nur für den kleinen Container.
- **Streuung:** Auf dem Notebook wichen die drei Läufe bei SJRWS um höchstens 15 % voneinander ab, Jersey schwankte mit 512 MB zwischen 5.300 und 7.700 Requests je Sekunde bei 32 Verbindungen und zwischen 12.900 und 22.200 bei 200. Auf dem Pi lagen die Läufe von SJRWS bei 2.900 bis 4.200 und bei 7.500 bis 11.500.
- **Lastgenerator:** Er lief auf demselben Rechner. Auf dem Pi kann er die Werte von SJRWS begrenzt haben.
- Die Zahlen gelten für kleine Antworten und nur zum Vergleich untereinander.

## Unter hoher Last

Gemessen auf dem Notebook in der Nacht zum 1. Januar 2027 mit `performance/matrix.sh`: 512 MB Heap, vier Kerne für den Server, vier für den Lastgenerator, je Fall drei Durchgänge von 8 Sekunden, Median. „SJRWS Servlet“ und „Jersey“ laufen im selben Jetty 12 von Felix, Jersey mit dem Servlet-Whiteboard von `org.eclipse.osgitech.rest` 1.2.3. SJRWS Netty wurde am Morgen mit den Änderungen, die sich aus der Nacht ergaben, noch einmal gemessen. In keinem Fall schlug ein Request fehl. Antworten je Sekunde:

| | SJRWS Servlet | Jersey | SJRWS JDK | SJRWS Jetty | SJRWS Netty |
|---|---:|---:|---:|---:|---:|
| Kleine Antwort, 16 Verbindungen | 147.633 | 114.112 | 148.412 | 149.447 | 140.763 |
| Kleine Antwort, 2000 | 112.444 | 116.880 | 116.888 | 128.822 | 120.048 |
| Request mit 200 KB, 16 | 49.542 | 47.110 | 50.161 | 50.450 | 44.417 |
| Request mit 200 KB, 2000 | 44.633 | 41.443 | 44.272 | 44.832 | 24.250 |
| Antwort mit 1 MB, 200 | 5.712 | 6.261 | 4.747 | 6.256 | 4.626 |
| Antwort mit 1 MB, 2000 | 6.268 | 6.067 | 5.863 | 5.944 | 3.490 |
| Strom mit 100 Events, 16 | 11.655 | 7.969 | 13.779 | 10.761 | 16.146 |
| Strom mit 100 Events, 2000 | 13.197 | 8.281 | 13.674 | 12.693 | 9.072 |

- **Gegen Jersey im selben Container** beantwortet SJRWS kleine Requests bis zu 29 % schneller und Event-Streams 38 bis 59 % schneller. Bei kleinen Antworten und 2000 Verbindungen lag Jersey 4 % vorn, das liegt im Bereich der Streuung.
- **`server.jdk` bei großen Antworten:** Der Webserver des JDK schickt eine Antwort ohne Länge in Stücken von 4 KB, jedes mit einem eigenen Systemaufruf. Bei bekannter Länge, zum Beispiel bei einem `byte[]` oder einer Datei, entfällt das.
- **`server.netty`** liegt bei Event-Streams auf wenigen Verbindungen vorn und bei großen Bodies auf sehr vielen hinten.

**75 Minuten alles gleichzeitig**, während Resources kamen und gingen (14.080 Wechsel je Server):

| | SJRWS Servlet | Jersey | SJRWS JDK | SJRWS Jetty | SJRWS Netty |
|---|---:|---:|---:|---:|---:|
| Speicher des Prozesses am Ende | 435 MB | 574 MB | 384 MB | 415 MB | 418 MB |
| Heap nach einer Bereinigung | 10,8 MB | 12,6 MB | 6,7 MB | 9,0 MB | 8,3 MB |
| Threads | 82 | 79 | 23 | 22 | 19 |
| Ein Wechsel wirkt nach, Median | 1 ms | 51 ms | 1 ms | 1 ms | 1 ms |

Heap, Threads und offene Dateien wuchsen bei keinem. Der lange Lauf von SJRWS Netty fand vor den oben genannten Änderungen statt.

**Injektion** mit dem Bundle `inject` kostet bei 16 Verbindungen etwa 1 bis 3 µs Prozessorzeit je Request.

Die Rohdaten liegen in `performance/results/notebook-load-2026-12-31/`.

## Drei Tage auf einem Raspberry Pi 5

Vom 30. Dezember 2026 bis zum 2. Januar 2027 liefen SJRWS JDK und SJRWS Netty 68 Stunden auf einem Raspberry Pi 5, neben einem Smart Home in Betrieb, mit `performance/steady.sh`: 32 MB Heap und die übrigen Einstellungen für kleine Geräte weiter unten. Jeder Server bekam gut vier Requests je Sekunde, darunter Uploads mit 200 KB und Antworten mit 1 MB, hielt vier Event-Ströme offen, und alle fünf Minuten kamen und gingen Services (3.278 Wechsel je Server):

| | SJRWS JDK | SJRWS Netty |
|---|---:|---:|
| Requests | 1.028.671 | 1.028.604 |
| Events | 981.184 | 981.192 |
| Speicher des Prozesses nach 1 Stunde | 85 MB | 96 MB |
| Speicher des Prozesses nach 24 Stunden | 86 MB | 97 MB |
| Speicher des Prozesses am Ende, zugleich das Maximum | 87 MB | 97 MB |
| Heap nach einer Bereinigung, nach 1 Stunde und am Ende | 7,5 und 7,4 MB | 8,9 und 8,3 MB |
| Threads | 22 | 17 |
| Offene Dateien | 37 | 47 |
| Prozessorzeit, Anteil eines Kerns | 0,5 % | 0,5 % |
| Ein Wechsel wirkt nach, Median | 9 ms | 14 ms |
| Stoppen aller Bundles am Ende | 0,7 s | 0,7 s |

- **Kein Wachstum:** Heap, Threads und offene Dateien blieben von der ersten bis zur letzten Stunde gleich. Nach dem Stoppen aller Bundles waren nur noch Plattform-Threads des JDK und des OSGi-Frameworks übrig. Virtuelle Threads zählte dieser Lauf nicht.
- **Sieben Event-Ströme von SJRWS JDK brachen ab**, verteilt auf drei Zeitpunkte; kein anderer Aufruf schlug fehl. Jedes Mal hatte der Strom gerade mit einer Extension begonnen, die einen Augenblick später wegfiel. SJRWS beendet den Strom dann absichtlich, weil er mit einem Objekt arbeitet, das es nicht mehr gibt. Inzwischen nennt das Log diese Ursache. Eine `EventSource` im Browser verbindet sich von selbst neu. Am Transport liegt das nicht.
- Der Lauf fand mit dem Stand vom 30. Dezember statt, vor den letzten Änderungen an `server.netty`.

Die Rohdaten liegen in `performance/results/raspberry-pi-5-steady-2026-12-30/`.

## Der Client unter Last

Gemessen auf dem Notebook in der Nacht zum 2. Januar 2027 mit `MODE=client performance/matrix.sh`: 512 MB Heap, vier Kerne für den Client, vier für den Server (immer SJRWS Netty), drei Runden zu 4 Sekunden je Fall, Median. Alle Aufrufer teilen sich einen Client und rufen erneut auf, sobald sie die Antwort gelesen haben. „Jersey“ ist der Jersey-Client 3.1.3 mit seinem Standard-Connector. Bei einem Aufrufer zeigt die Tabelle die Prozessorzeit je Aufruf aus einem Plattform-Thread, bei 16 und 200 Aufrufern die Aufrufe je Sekunde aus virtuellen Threads:

| | `jdk` | `apache` | `jetty` | `netty` | Jersey |
|---|---:|---:|---:|---:|---:|
| Kleine Antwort, 1 Aufrufer | 786 µs | 104 µs | 552 µs | 237 µs | 123 µs |
| Kleine Antwort, 16 Aufrufer | 13.405/s | 49.325/s | 22.000/s | 60.888/s | 21.071/s |
| Kleine Antwort, 200 Aufrufer | 17.325/s | 40.100/s | 18.456/s | 63.788/s | 22.049/s |
| Request mit 200 KB, 1 Aufrufer | 631 µs | 139 µs | 555 µs | 293 µs | 132 µs |
| Request mit 200 KB, 16 Aufrufer | 10.575/s | 20.554/s | 16.217/s | 19.333/s | 16.789/s |
| Request mit 200 KB, 200 Aufrufer | 2.935/s | 11.703/s | 10.936/s | 10.753/s | 14.470/s |
| Antwort mit 1 MB, 1 Aufrufer | 2.139 µs | 309 µs | 952 µs | 876 µs | 321 µs |
| Antwort mit 1 MB, 16 Aufrufer | 2.467/s | 5.870/s | 5.720/s | 3.158/s | 5.798/s |
| Antwort mit 1 MB, 200 Aufrufer | 1.436/s | 4.781/s | 4.545/s | 2.337/s | 4.797/s |
| `SseEventSource`, 100 Events, 1 Aufrufer | 1.538 µs | 763 µs | 717 µs | 466 µs | 1.091 µs |
| `SseEventSource`, 100 Events, 16 Aufrufer | 5.331/s | 12.281/s | 9.488/s | 10.818/s | 2.805/s |
| `SseEventSource`, 100 Events, 200 Aufrufer | 6.805/s | 10.195/s | 7.872/s | 9.602/s | 3.285/s |

- **`apache`** braucht für einzelne Aufrufe mit und ohne große Bodys die wenigste Prozessorzeit unserer Transporte und ist etwa so schnell wie Jersey oder schneller, außer bei großen Requests mit 200 Aufrufern.
- **`netty`** ist bei vielen kleinen Aufrufen am schnellsten. Ein Thread erledigt seine ganze Netzwerkarbeit, deshalb fällt er bei großen Antworten an viele Aufrufer zurück.
- **`jdk`** ist in fast allen Fällen am langsamsten. Der Aufwand steckt im HTTP-Client des JDK selbst, siehe [Transporte](./configuration#transporte). Er bleibt der Standard, weil er keine weitere Bibliothek braucht. Eine Anwendung, die oft oder mit großen Bodys aufruft, sollte `apache` verwenden.
- **Event-Streams:** Die Event-Quelle von SJRWS kommt mit einem virtuellen Thread aus. Bei 200 virtuellen Aufrufern hatte der Prozess höchstens 15 Betriebssystem-Threads, mit Jersey 112 bis 177.

Die Messung hat zwei Fehler gefunden, beide sind behoben: `netty` las große Antworten mit etwa einem Viertel der Geschwindigkeit (vor der Nacht behoben), und bei `apache` konnte das Schließen einer Event-Quelle mit „Inconsistent codec state“ scheitern, während gerade ein Event ankam (siebenmal in der ganzen Nacht, kein anderer Aufruf schlug fehl).

Die Rohdaten liegen in `performance/results/notebook-client-2027-01-01/`.

## Einstellungen für kleine Geräte

```sh
java -Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:+ExitOnOutOfMemoryError …
```

`ExitOnOutOfMemoryError` ist wichtig: Eine JVM ohne Heap antwortet sonst nicht mehr, beendet sich aber auch nicht. So kann sie neu gestartet werden.

Wer weniger Last erwartet, spart mit kleineren Grenzen zusätzlich:

```properties
sjrws.max.requests=16
sjrws.max.connections=32
sjrws.max.entity.size=65536
```

## Was die Transporte brauchen

Ohne OSGi, 128 MB, 1 Prozessor, Einstellungen wie oben:

| | JDK | Jetty | Netty |
|---|---:|---:|---:|
| Speicher nach dem Start | 55 MB | 61 MB | 62 MB |
| Spitze unter Last, vom Container gezählt | 71 MB | 47 MB | 73 MB |
| Requests je Sekunde, 32 Verbindungen | 13.900 | 20.600 | 13.300 |
| Requests je Sekunde, 200 Verbindungen | 10.000 | 11.900 | 8.100 |

Diese drei liefen gleichzeitig. Die Unterschiede sind klein, entscheidend ist eher, was schon vorhanden ist.

## Warum das so ist

- Jeder Request läuft in einem virtuellen Thread, im Servlet-Container im Thread des Containers. Wartende Requests kosten nur wenige Kilobyte und keinen Thread des Betriebssystems. Für die Wartezeit aller Requests eines Servers gibt es einen einzigen Timer.
- Bodies werden durchgereicht, nicht zwischengespeichert, wo es die Spezifikation erlaubt.
- Reflection findet einmal beim Registrieren statt, nicht bei jedem Request.
- Änderungen im Whiteboard werden gesammelt. 200 Resources beim Start führen zu genau einer Änderung am `JakartarsServiceRuntime`.
