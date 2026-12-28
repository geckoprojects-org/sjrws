# TLS

Die Einstellungen sind für Server und Client gleich, nur der Präfix unterscheidet sich: `sjrws.tls.` für den Server und `sjrws.client.tls.` für den Client. Bereiche, Gründe und Fehlermeldungen jeder Einstellung stehen unter [Konfiguration](./configuration#tls).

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

## Client-Zertifikate in der Anwendung

Mit `client.auth=optional` oder `mandatory` prüft der Server das Zertifikat des Clients im TLS-Handshake gegen den Trust Store. Die Anwendung erfährt danach, wer der Client ist:

| Zugriff | Inhalt |
|---|---|
| `SecurityContext.getUserPrincipal()` | der Inhaber (Subject) des Client-Zertifikats als `X500Principal`, ohne Zertifikat `null` |
| `SecurityContext.getAuthenticationScheme()` | `CLIENT_CERT`, ohne Zertifikat `null` |
| `ContainerRequestContext.getProperty("jakarta.servlet.request.X509Certificate")` | die geprüfte Kette als `X509Certificate[]`, das Zertifikat des Clients zuerst. Ohne Zertifikat `null` |
| `@Context SSLSession` | die TLS-Sitzung der Verbindung, als Parameter oder Feld |

`isUserInRole` liefert immer `false`, Rollen vergibt die Anwendung selbst. Ein Filter, der mit `setSecurityContext` einen eigenen Kontext setzt, ersetzt den des Zertifikats.

```java
@Provider
@Priority(Priorities.AUTHENTICATION)
public class CertificateFilter implements ContainerRequestFilter {

	@Override
	public void filter(ContainerRequestContext request) {
		Principal client = request.getSecurityContext().getUserPrincipal();
		if (client == null) {
			request.abortWith(Response.status(Response.Status.UNAUTHORIZED).build());
			return;
		}
		X509Certificate[] chain = (X509Certificate[]) request.getProperty("jakarta.servlet.request.X509Certificate");
		// client.getName() ist zum Beispiel "CN=sensor-17,O=Example", chain[0] das Zertifikat dazu
	}
}
```

Das gilt für `server.jdk`, `server.jetty` und `server.netty`. Es zählt nur, was der Server selbst im Handshake geprüft hat. Header wie `X-Client-Cert`, die ein Reverse Proxy setzen kann, wertet SJRWS nicht aus, denn jeder Client kann sie senden.

Ohne TLS gibt es keine `SSLSession`. Injiziert wird dann ein Stellvertreter, der bei der ersten Benutzung eine `IllegalStateException` mit dem Grund meldet. Wer beide Fälle bedient, fragt vorher `SecurityContext.isSecure()`.

In einem Servlet-Container prüft der Container das Zertifikat. Hat sein eigener Sicherheitskontext einen Benutzer, gilt dieser. Sonst liefert SJRWS Principal und Kette aus dem Attribut `jakarta.servlet.request.X509Certificate` wie oben. Eine `SSLSession` gibt es dort nur, wenn der Container sie als Attribut `jakarta.servlet.request.ssl_session` anbietet. Jetty tut das nicht.

Kann ein Store oder eine Passwortdatei nicht gelesen werden, nennt die Meldung die betroffene Eigenschaft.

Ohne OSGi gelten die Methoden der Jakarta-API: `protocol("HTTPS")` und `sslContext(...)` für den Server, `trustStore(...)`, `keyStore(...)` und `sslContext(...)` für den Client.

Der Client prüft Zertifikat und Hostnamen immer. Einen `HostnameVerifier` lehnt er mit einer `UnsupportedOperationException` ab, statt ihn zu ignorieren. Für ein eigenes Zertifikat im Testbetrieb genügt ein Trust Store.
