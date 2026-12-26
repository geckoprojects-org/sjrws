# JSON

Der Kern enthält kein JSON. Es gibt zwei Module, die sich auch kombinieren lassen.

| Modul | Für | Braucht zusätzlich |
|---|---|---|
| `json.nano` | `Map`, `List`, `JsonObject`, `JsonArray` | nanojson (33 KB) |
| `json.b` | beliebige Klassen und Records, JSON-P | eine Implementierung von JSON-B und JSON-P, zum Beispiel Yasson und Parsson |

Ohne OSGi genügt das Modul im Classpath, Server und Client finden es selbst. Abschalten lässt sich das mit der Eigenschaft `jakarta.ws.rs.loadServices=false`. In OSGi ist jedes Modul eine Extension für alle Anwendungen und Clients.

```java
@GET
@Produces(MediaType.APPLICATION_JSON)
public Map<String, Object> status() {
	return Map.of("ok", true, "temperature", 21.5);
}
```

- Die Provider der Anwendung haben immer Vorrang, auch die vorgeschriebenen Standard-Provider.
- Ungültiges JSON beantwortet der Server mit 400. Beim Client gibt es eine `ProcessingException`.
- `json.nano` erlaubt höchstens 100 Ebenen, damit tief verschachtelte Daten den Stack nicht füllen.
- Eine eigene `Jsonb`-Instanz liefert ein `ContextResolver<Jsonb>`.

## EMF

Die Message Body Reader und Writer von Eclipse Fennec sind gewöhnliche Extensions und werden wie jede andere gebunden, siehe [Client-Bindung](./osgi-client). `org.eclipse.fennec.codec.rest` importiert derzeit noch Jersey-Pakete und `jakarta.ws.rs` nur bis Version 4 (ausschließlich). Bis das dort geändert ist, lässt es sich mit SJRWS nicht auflösen.
