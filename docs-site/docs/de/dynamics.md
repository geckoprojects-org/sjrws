# Dynamik der Services

In OSGi kann jeder Service jederzeit kommen und gehen. Darauf kann man sich verlassen:

1. Kehrt `unregister()` zurück, nimmt der Endpunkt keine neuen Requests für den Service mehr an.
2. Laufende Requests werden zu Ende geführt. Das Abmelden wartet darauf, aber höchstens `sjrws.shutdown.timeout` Sekunden, ohne Angabe fünf. Danach wird der Service freigegeben, sobald der letzte Request fertig ist.
3. Offene Event-Streams (SSE) und ausgesetzte Antworten des Service werden beendet, sie halten das Abmelden nicht auf. Eine Extension wird von jedem Request ihrer Anwendung benutzt. Wird sie abgemeldet, enden deshalb alle Streams der Anwendung, die begonnen haben, während sie angemeldet war. Clients verbinden sich neu, `SseEventSource` und Browser tun das von selbst.
4. Jeder geholte Service wird genau einmal zurückgegeben. Ein Service, der zu keiner Anwendung gehört, wird nur einmal geholt, um seine Klasse zu erfahren. Danach bleibt eine Komponente, die erst beim Holen aktiviert wird, in Ruhe.
5. Verlangt ein Service eine Extension, läuft er nie ohne sie.
6. Eine Änderung betrifft nur die Anwendungen, zu denen der Service gehört. Ein offener Event-Stream blockiert weder den Umbau noch andere Requests.
7. Der Austausch ist atomar: Ein Request sieht entweder den alten oder den neuen Stand.

Beim Stoppen des Whiteboards gilt eine gemeinsame Frist für alle Services: Der Server wartet `sjrws.shutdown.timeout` Sekunden auf laufende Requests, das Stoppen insgesamt höchstens doppelt so lange. Services, die ein Request dann noch benutzt, gibt das Framework zurück.

### Im Servlet Whiteboard

Mit `server.servlet` hat jede Anwendung ein eigenes Servlet im Container, außer mit `sjrws.session.shared`. Kommt oder geht eine Resource oder Extension, bleibt das Servlet, und es gilt alles oben Gesagte. Wird aber eine ganze Anwendung abgemeldet, meldet SJRWS ihr Servlet ab, und zwischen der Zuordnung eines Requests und seinem Aufruf liegt im Container ein Moment: Ein Request an genau diese Anwendung, der in diesen Moment fällt, bekommt von Apache Felix HTTP den Status 500 statt 404. Im Test mit acht Aufrufern und 25 abgemeldeten Anwendungen traf es in jedem fünften Lauf ein bis zwei von rund 1500 Requests. Andere Anwendungen sind nicht betroffen, und der Request galt einer Anwendung, die es nicht mehr gibt. Die Antwort trägt keinen Header `X-Error-Id`, daran ist sie von einem Fehler der Anwendung zu unterscheiden.

## Ruhiger Start

Beim Start melden sich viele Services kurz nacheinander an. Das Whiteboard sammelt Änderungen, während es arbeitet, und verarbeitet sie gemeinsam. Der `JakartarsServiceRuntime` ändert sich nur, wenn sich wirklich etwas geändert hat.

Damit das so bleibt, helfen einige Regeln in den eigenen Komponenten:

- `configurationPolicy = REQUIRE` für alles, was eine Konfiguration erwartet, auch wenn sie leer sein darf. Mit `OPTIONAL` startet die Komponente erst ohne und dann noch einmal mit Konfiguration.
- Pflicht-Referenzen, wo etwas gebraucht wird. Optionale Referenzen führen zu Zwischenzuständen.
- `ReferencePolicyOption.GREEDY` nur, wenn der Wechsel zu einem besseren Service die Reaktivierung wert ist.
