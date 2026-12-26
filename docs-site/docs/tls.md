# TLS

Die Einstellungen sind für Server und Client gleich, nur der Präfix unterscheidet sich: `sjrws.tls.` für den Server und `sjrws.client.tls.` für den Client.

| Eigenschaft | Standard | Bedeutung |
|---|---|---|
| `keystore` | keiner | Pfad zum Schlüssel und Zertifikat, schaltet beim Server TLS ein |
| `keystore.type` | `PKCS12` | Format |
| `keystore.password` | | besser: `keystore.password.file` |
| `keystore.password.file` | | Datei, in der nur das Passwort steht |
| `truststore` | Zertifizierungsstellen des JDK | wem vertraut wird |
| `truststore.type`, `truststore.password`, `truststore.password.file` | | wie beim Key Store |
| `client.auth` | `none` | `optional` oder `mandatory`: Clients weisen sich mit einem Zertifikat aus. Braucht `truststore` |
| `protocols` | `TLSv1.3,TLSv1.2` | ältere Versionen werden abgelehnt |
| `ciphers` | die des JDK | |

```properties
sjrws.host=0.0.0.0
sjrws.port=8443
sjrws.tls.keystore=/etc/sjrws/server.p12
sjrws.tls.keystore.password.file=/etc/sjrws/password
```

`client.auth` ohne `truststore` wird abgelehnt und der Server startet nicht. Sonst würde jedes Zertifikat genügen, das irgendeine öffentliche Zertifizierungsstelle ausgestellt hat. In den Trust Store gehören die Zertifikate der erlaubten Clients oder die eigene Zertifizierungsstelle.

Kann ein Store oder eine Passwortdatei nicht gelesen werden, nennt die Meldung die betroffene Eigenschaft.

Ohne OSGi gelten die Methoden der Jakarta-API: `protocol("HTTPS")` und `sslContext(...)` für den Server, `trustStore(...)`, `keyStore(...)` und `sslContext(...)` für den Client.

Der Client prüft Zertifikat und Hostnamen immer. Einen `HostnameVerifier` lehnt er mit einer `UnsupportedOperationException` ab, statt ihn zu ignorieren. Für ein eigenes Zertifikat im Testbetrieb genügt ein Trust Store.
