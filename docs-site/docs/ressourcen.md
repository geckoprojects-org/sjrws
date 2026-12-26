# Ressourcenverbrauch

## Vergleich mit dem Whiteboard auf Basis von Jersey

Beide Whiteboards laufen mit derselben Anwendung (20 Resources) in einem Container mit Java 25. SJRWS nutzt den Transport `server.jdk`, das Gegenstück ist `org.eclipse.osgitech.rest.jetty` 1.2.3 mit Jersey 3.1.3 und Jetty 11. Gemessen am 26.12.2026 auf einem Notebook, Lastgenerator auf demselben Rechner. Angegeben ist der Median aus drei Läufen.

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

SJRWS läuft mit diesen Einstellungen auch noch mit einer Grenze von 96 MB und einem halben Prozessor fehlerfrei durch, mit rund 6.000 Requests je Sekunde. Viel Reserve bleibt dann nicht: Der Container zählte in der Spitze 95 MB (die Grenze entspricht 101 MB), einschließlich zwischengespeicherter Dateien.

Die Zahlen gelten für kleine Antworten und nur zum Vergleich untereinander. Bei SJRWS wichen die drei Läufe um höchstens 15 % voneinander ab. Jersey schwankte mit 512 MB stärker: 5.300 bis 7.700 Requests je Sekunde bei 32 Verbindungen, 12.900 bis 22.200 bei 200. Ein früherer Lauf kam auf 9.900 und 24.600. Auf einem Raspberry Pi wurde noch nicht gemessen. Der Vergleich lässt sich mit `performance/run.sh 128m 1` wiederholen.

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
