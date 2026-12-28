# TLS

The settings are the same for server and client, only the prefix differs: `sjrws.tls.` for the server and `sjrws.client.tls.` for the client. Ranges, reasons and error messages of every setting are listed under [Configuration](./configuration#tls).

| Property | Default | Meaning |
|---|---|---|
| `keystore` | none | path to the key and certificate, switches TLS on for the server |
| `keystore.type` | `PKCS12` | format |
| `keystore.password` | | better: `keystore.password.file` |
| `keystore.password.file` | | file that contains only the password |
| `truststore` | certificate authorities of the JDK | who is trusted |
| `truststore.type`, `truststore.password`, `truststore.password.file` | | as for the key store |
| `client.auth` | `none` | `optional` or `mandatory`: clients identify themselves with a certificate. Needs `truststore` |
| `protocols` | `TLSv1.3,TLSv1.2` | older versions are rejected |
| `ciphers` | those of the JDK | |

```properties
sjrws.host=0.0.0.0
sjrws.port=8443
sjrws.tls.keystore=/etc/sjrws/server.p12
sjrws.tls.keystore.password.file=/etc/sjrws/password
```

`client.auth` without `truststore` is rejected and the server does not start. Otherwise any certificate issued by any public certificate authority would be enough. The trust store should contain the certificates of the allowed clients or your own certificate authority.

## Client certificates in the application

With `client.auth=optional` or `mandatory` the server checks the certificate of the client in the TLS handshake against the trust store. After that the application learns who the client is:

| Access | Content |
|---|---|
| `SecurityContext.getUserPrincipal()` | the holder (subject) of the client certificate as `X500Principal`, `null` without a certificate |
| `SecurityContext.getAuthenticationScheme()` | `CLIENT_CERT`, `null` without a certificate |
| `ContainerRequestContext.getProperty("jakarta.servlet.request.X509Certificate")` | the verified chain as `X509Certificate[]`, the certificate of the client first. `null` without a certificate |
| `@Context SSLSession` | the TLS session of the connection, as a parameter or field |

`isUserInRole` always returns `false`, the application assigns roles itself. A filter that sets a context of its own with `setSecurityContext` replaces the one of the certificate.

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
		// client.getName() is for example "CN=sensor-17,O=Example", chain[0] is the matching certificate
	}
}
```

This applies to `server.jdk`, `server.jetty` and `server.netty`. Only what the server itself has checked in the handshake counts. SJRWS does not evaluate headers such as `X-Client-Cert`, which a reverse proxy can set, because any client can send them.

Without TLS there is no `SSLSession`. A stand-in is injected then, which reports an `IllegalStateException` with the reason on first use. Whoever serves both cases asks `SecurityContext.isSecure()` beforehand.

In a servlet container the container checks the certificate. If its own security context has a user, that one applies. Otherwise SJRWS supplies principal and chain from the attribute `jakarta.servlet.request.X509Certificate` as above. An `SSLSession` exists there only if the container offers it as the attribute `jakarta.servlet.request.ssl_session`. Jetty does not do that.

If a store or a password file cannot be read, the message names the affected property.

Without OSGi the methods of the Jakarta API apply: `protocol("HTTPS")` and `sslContext(...)` for the server, `trustStore(...)`, `keyStore(...)` and `sslContext(...)` for the client.

The client always checks certificate and host name. It rejects a `HostnameVerifier` with an `UnsupportedOperationException` instead of ignoring it. For a certificate of your own in test operation a trust store is enough.
