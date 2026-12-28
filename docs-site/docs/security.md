# Security

The defaults are secure, and anything insecure has to be switched on deliberately. The basis is the OWASP Top 10 and the REST Security Cheat Sheet.

| OWASP Top 10 | What SJRWS does |
|---|---|
| Broken Access Control | The server listens on loopback only. Paths are checked and normalized before the resource is selected, ambiguous ones are rejected with 400. No CORS. A name binding also applies when it is on the implementing method, on a superclass or on an interface, so that an authentication filter never drops out unnoticed. |
| Cryptographic Failures | TLS from 1.2. The client always checks certificate and host name. |
| Injection | Header names and values are checked. XML without DTD and external entities. |
| Insecure Design | Limits for body, headers, requests, connections and duration of receiving. Overload ends with 503. An `Accept` header with more than 32 media types is rejected with 400. |
| Security Misconfiguration | Responses get `X-Content-Type-Options`, `Cache-Control: no-store`, `Content-Security-Policy`, `Referrer-Policy` and, with TLS, `Strict-Transport-Security`, unless the application sets something else. No `Server` header. |
| Vulnerable Components | Few dependencies. The CI creates an SBOM and searches it for known vulnerabilities. |
| Authentication Failures | Clients can be identified through certificates. Anything more belongs in a `ContainerRequestFilter` of the application. |
| Software and Data Integrity | No Java serialization. Releases are signed, actions of the CI are pinned by SHA. |
| Logging Failures | Errors get an ID that is in the response and in the log. Query, headers, bodies and client addresses are not in the log. |
| Server-Side Request Forgery | The client does not follow redirects. |

Error responses contain no stack traces, class names or messages of exceptions.

In detail this includes:

- **Cookies.** Name, value and attributes are checked when writing and are not put in quotation marks, because browsers end a value at the first semicolon. The name must be a token. The value may only contain visible ASCII characters without quotation marks, comma, semicolon and backslash; `Path`, `Domain` and `Comment` may contain no semicolon and no control characters. Everything else ends with an `IllegalArgumentException`, and the server then responds with 500. Therefore encode values from outside beforehand, for example with Base64 or percent-encoding.
- **Reading cookies.** In the `Cookie` header only the semicolon separates, a comma belongs to the value. With `Set-Cookie`, unknown or invalid attributes are ignored, and `Expires` is read leniently (RFC 6265). A faulty cookie or a faulty link does not hide the others.
- **Entity tags.** Only `"…"` and `W/"…"` are read. A value with quotation marks or control characters cannot be written.
- **Weights.** `q` in `Accept` headers must be a number from 0 to 1, otherwise the response is 400. For languages the longest matching range decides: `en-gb;q=0, en` excludes British English, and `en-US` is not served with a variant `en`.
- **XML.** A DTD leads to 400 for `DOMSource`, `SAXSource` and `StreamSource`. A `StreamSource` is checked once in advance for this, because the application reads it with a parser of its own. Faulty XML is not printed to `System.err`.
- **Files.** A parameter of type `File` or `Path` is a temporary file that only the user of the process can read. The server deletes it as soon as the request is completed. If you need it longer, move it before that. On the client (`response.readEntity(File.class)`) and with `EntityPart.getContent(File.class)` the file belongs to the application, which must delete it itself.
- **Character set.** If Java does not know the character set of a response, UTF-8 is written and also named as such in the `Content-Type`. An entity of type `boolean` must be `true` or `false`.

## What the application has to do itself

- authenticate users and check permissions
- a protection against CSRF, if browsers authenticate with cookies
- validate input against the business rules
- set `sjrws.allowed.hosts` behind a reverse proxy. `X-Forwarded-*` is ignored

## Reporting vulnerabilities

Please do not report them as a public issue, but through "Report a vulnerability" in the [repository](https://github.com/geckoprojects-org/sjrws/security).
