# Ressourcenverbrauch

## Vergleich mit dem Whiteboard auf Basis von Jersey

Kurz gefasst: SJRWS braucht deutlich weniger Threads, Klassen und Speicher. Beim Durchsatz hängt der Abstand stark von der Umgebung ab: In einem kleinen Container mit den Voreinstellungen der JVM ist er groß, mit fest zugeteilten Prozessoren ohne Container klein. Deshalb stehen hier mehrere Messungen nebeneinander.

### Raspberry Pi 5

Gemessen am 26.12.2026 auf einem Raspberry Pi 5 mit 8 GB, Ubuntu 26.04 und OpenJDK 25, ohne Container, mit `performance/device.sh`. Die Grenzen setzt systemd (`MemoryMax`, `CPUQuota`), der Server läuft auf zwei festen Kernen, der Lastgenerator auf den beiden anderen. Andere Dienste liefen auf dem Gerät nebenher. Drei Runden, angegeben ist der Median, in Klammern der kleinste und der größte Wert. Die Rohdaten liegen in `performance/results/`.

**512 MB, 2 Kerne, Standardwerte der JVM**

| | SJRWS | Jersey |
|---|---:|---:|
| Erreichbar nach | 1,5 s | 2,9 s |
| Speicher nach dem Start (RSS) | 130 MB | 163 MB |
| Speicher nach der Last (RSS) | 178 MB | 262 MB |
| Spitze, vom System gezählt | 158 MB | 256 MB |
| Threads nach der Last | 21 | 217 |
| Requests je Sekunde, 32 Verbindungen | 3.900 (2.900 bis 4.200) | 1.200 (1.000 bis 1.200) |
| Requests je Sekunde, 200 Verbindungen | 8.300 (7.500 bis 11.500) | 1.100 (1.100 bis 1.200) |
| 99 % der Antworten bei 200 Verbindungen | 87 ms | 1.117 ms |

**128 MB, 1 Kern, Einstellungen wie unten**

| | SJRWS | Jersey |
|---|---:|---:|
| Spitze, vom System gezählt | 112 MB | über der Grenze |
| Requests je Sekunde, 32 Verbindungen | 4.200 (4.100 bis 4.400) | in allen drei Runden unter Last vom System beendet |
| Requests je Sekunde, 200 Verbindungen | 4.000 (3.800 bis 4.100) | |
| 99 % der Antworten bei 200 Verbindungen | 83 ms | |

**Mit 96 MB und einem halben Kern wurde auch SJRWS in allen drei Runden unter Last vom System beendet.** Auf dem Pi sind 128 MB die kleinste gemessene Grenze, mit wenig Reserve. Der Speicherbedarf liegt dort rund 40 bis 50 MB höher als auf dem Notebook, die Ursache ist noch nicht untersucht.

Einschränkungen: Der Lastgenerator lief auf demselben Gerät und kann die Werte von SJRWS begrenzt haben. Die Werte gelten für kleine Antworten.

### Notebook, im Container

Beide Whiteboards laufen mit derselben Anwendung (20 Resources) in einem Container mit Java 25. SJRWS nutzt den Transport `server.jdk`, das Gegenstück ist `org.eclipse.osgitech.rest.jetty` 1.2.3 mit Jersey 3.1.3 und Jetty 11. Gemessen am 26.12.2026 auf einem Notebook, Lastgenerator auf demselben Rechner. Angegeben ist der Median aus drei Läufen.

In einem Container mit 512 MB und 2 Prozessoren wählt die JVM von sich aus den seriellen Garbage Collector und 128 MB Heap. Jersey wird dort sehr langsam, SJRWS nicht. Ohne Container, mit derselben Prozessor-Grenze, erreichte Jersey in einem einzelnen Lauf rund 42.000 Requests je Sekunde und mit zwei fest zugeteilten Kernen rund 69.000, SJRWS 80.000 und 100.000. **Der große Abstand in der folgenden Tabelle gilt also nur für diese Umgebung.**

**512 MB, 2 Prozessoren, Standardwerte der JVM**

| | SJRWS | Jersey |
|---|---:|---:|
| Bundles, mit SCR und ConfigurationAdmin | 13 | 42 |
| Größe der Bundles | 1,4 MB | 10 MB |
| Geladene Klassen | 3589 | 5118 |
| Speicher nach dem Start | 81 MB | 108 MB |
| Speicher nach der Last | 131 MB | 217 MB |
| Heap nach der Last | 7 MB | 13 MB |
| Threads nach der Last | 21 | 217 |
| Requests je Sekunde, 32 Verbindungen | 69.200 | 5.600 |
| Requests je Sekunde, 200 Verbindungen | 63.000 | 13.300 |
| 99 % der Antworten bei 200 Verbindungen | 18,5 ms | 66,9 ms |

**128 MB, 1 Prozessor, Einstellungen wie unten**

| | SJRWS | Jersey |
|---|---:|---:|
| Speicher nach dem Start | 72 MB | 91 MB |
| Requests je Sekunde, 32 Verbindungen | 22.200 | 4.500 |
| Requests je Sekunde, 200 Verbindungen | 20.400 | bricht ab, Server beendet sich |

Im Container auf dem Notebook läuft SJRWS mit diesen Einstellungen auch noch mit einer Grenze von 96 MB und einem halben Prozessor fehlerfrei durch, mit rund 6.000 Requests je Sekunde. Viel Reserve bleibt dann nicht: Der Container zählte in der Spitze 95 MB (die Grenze entspricht 101 MB), einschließlich zwischengespeicherter Dateien. Auf dem Raspberry Pi 5 reicht das nicht, siehe oben.

Die Zahlen gelten für kleine Antworten und nur zum Vergleich untereinander. Bei SJRWS wichen die drei Läufe um höchstens 15 % voneinander ab. Jersey schwankte mit 512 MB stärker: 5.300 bis 7.700 Requests je Sekunde bei 32 Verbindungen, 12.900 bis 22.200 bei 200. Ein früherer Lauf kam auf 9.900 und 24.600. Der Vergleich lässt sich mit `performance/run.sh 128m 1` wiederholen.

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

- Jeder Request läuft in einem virtuellen Thread. Wartende Requests kosten nur wenige Kilobyte und keinen Thread des Betriebssystems.
- Bodies werden durchgereicht, nicht zwischengespeichert, wo es die Spezifikation erlaubt.
- Reflection findet einmal beim Registrieren statt, nicht bei jedem Request.
- Änderungen im Whiteboard werden gesammelt. 200 Resources beim Start führen zu genau einer Änderung am `JakartarsServiceRuntime`.
