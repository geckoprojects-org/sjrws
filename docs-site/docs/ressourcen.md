# Ressourcenverbrauch

## Vergleich mit dem Whiteboard auf Basis von Jersey

Beide Whiteboards laufen mit derselben Anwendung (20 Resources) in einem Container mit Java 25. SJRWS nutzt den Transport `server.jdk`, das Gegenstück ist `org.eclipse.osgitech.rest.jetty` 1.2.3 mit Jersey 3.1.3 und Jetty 11. Gemessen am 26.12.2026 auf einem Notebook, Lastgenerator auf demselben Rechner.

**512 MB, 2 Prozessoren, Standardwerte der JVM**

| | SJRWS | Jersey |
|---|---:|---:|
| Bundles | 10 | 42 |
| Größe der Bundles | 0,9 MB | 10 MB |
| Geladene Klassen | 3186 | 5118 |
| Speicher nach dem Start | 76 MB | 108 MB |
| Speicher nach der Last | 127 MB | 216 MB |
| Heap nach der Last | 6 MB | 13 MB |
| Threads nach der Last | 20 | 217 |
| Requests je Sekunde, 32 Verbindungen | 70.300 | 9.900 |
| Requests je Sekunde, 200 Verbindungen | 62.600 | 24.600 |
| 99 % der Antworten bei 200 Verbindungen | 17,5 ms | 59,8 ms |

**128 MB, 1 Prozessor, Einstellungen wie unten**

| | SJRWS | Jersey |
|---|---:|---:|
| Speicher nach dem Start | 68 MB | 91 MB |
| Requests je Sekunde, 32 Verbindungen | 20.200 | 4.700 |
| Requests je Sekunde, 200 Verbindungen | 19.600 | bricht ab, Speicher voll |

SJRWS läuft mit diesen Einstellungen auch noch mit 96 MB und einem halben Prozessor durch, die Spitze lag bei 79 MB.

Die Zahlen gelten für kleine Antworten und nur zum Vergleich untereinander. Wiederholungen weichen um etwa 15 % voneinander ab, auf einem Raspberry Pi wurde noch nicht gemessen. Der Vergleich lässt sich mit `performance/run.sh 128m 1` wiederholen.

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
