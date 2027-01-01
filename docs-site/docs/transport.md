# Custom transports

Server and client each know HTTP only through one small interface. Another web server or client, for example Apache HttpClient, is a bundle of its own.

## Server

```java
public final class MyTransport implements ServerTransport {
	@Override
	public Connector start(RequestHandler handler, ServerOptions options) throws IOException { … }
}
```

For every request the transport creates an `Exchange` and calls `handler.handle(exchange)` in a virtual thread.

| Duty of the transport | Help |
|---|---|
| apply all values from `ServerOptions` | |
| at most `maxRequests` at the same time | `RequestLimiter` takes care of this and of the 503 response. When stopping, it rejects new requests. Counting lasts as long as `handle` runs. `maxSuspended` and `suspendTimeout` are applied by the core |
| `requestTimeout` for headers, body and for clients that do not take the response | `Watchdog` ends what takes too long with one virtual thread per server, in case the web server has no timeout for it |
| if the response sets `Connection: close`, close the connection afterwards | the core requires this for every 400, because the end of such a request is not certain |
| after a response with `Connection: close`, keep reading what the client still sends and discard it (`lingers()` returns `true`) | `Lingering`. Whoever closes with unread bytes resets the connection, and the client loses the response. If the web server cannot do this, it stays at `false`: the core then discards the rest before the response |
| return `rawPath()` unchanged | the core checks and normalizes |
| `flush()` sends all the way to the client | important for event streams |
| `abort()` ends the connection, even while another thread is writing | the client must recognize an incomplete response |
| `suspend()`: the response comes later or from another thread | only needed if the server has to know this |
| `onDisconnect(listener)`: call the listener once when the client closes the connection before the response is finished | is called after `suspend()`. The listener does not block and may come from an I/O thread. Return `true` only if the transport also notices it while nothing is being written. With `false` the core ends waiting requests with their timeout and writes comment lines into silent event streams |
| `commit(status, headers, length)`: `length` is the length of the body, `0` for an empty body with `Content-Length: 0`, `-1` for unknown | with `Exchange.NO_BODY` (response to `HEAD`, status 1xx, 204, 304) send the headers unchanged: no body, no `Content-Length` or `Transfer-Encoding` of your own. Only then do the headers contain a `Content-Length`, if the length is known |
| `sslSession()`: the TLS session of the connection | only with TLS. From it the core reads the verified client certificate for `SecurityContext` and the request property, see [TLS](./tls#client-certificates-in-the-application). A transport without `SSLSession` overrides `clientCertificates()`. Never return the content of a header |
| end waiting requests and event streams in `stop()` before closing the connections | `RequestLimiter.awaitIdle` calls `RequestHandler.endSuspended` for this and waits for their responses |
| `stop()` leaves neither threads nor ports behind | |

`createEndpoint` is optional and returns an endpoint for a server that someone else has started.

The transport is **made known** in OSGi as a service of type `ServerTransport`, otherwise through `META-INF/services/org.gecko.sjrws.server.transport.ServerTransport`.

It can be **checked** with the shared tests from `org.gecko.sjrws.server.tests`. All supplied transports pass them:

```xml
<plugin>
  <artifactId>maven-surefire-plugin</artifactId>
  <configuration>
    <dependenciesToScan>
      <dependency>org.geckoprojects.sjrws:org.gecko.sjrws.server.tests</dependency>
    </dependenciesToScan>
  </configuration>
</plugin>
```

The module is not published, but is part of the source code.

### Differences between the supplied transports

All of them pass the same tests. Where HTTP leaves room or the web server itself responds before SJRWS sees the request, they behave differently:

| Case | `server.jdk` | `server.jetty` | `server.netty` |
|---|---|---|---|
| Request that the web server cannot read | 400 with a short English page of the JDK, without the headers from [Security](./security). It names the error and sometimes a Java exception, but no data of the application | 400 without a body | 400 without a body |
| Headers larger than `sjrws.max.header.size` | connection is closed without a response | 431 | 431 |
| Client does not take the response | ends after `sjrws.request.timeout` | ends after `sjrws.idle.timeout` | ends after `sjrws.request.timeout` |
| Client closes the connection while its request is waiting or its event stream is silent | is only noticed when writing | like `server.jdk`. Only a reset of the stream with HTTP/2 on a standalone Jetty is reported by Jetty immediately | is noticed immediately, as long as the client has not already sent the next request |
| `HEAD` for a response of unknown length | neither `Content-Length` nor `Transfer-Encoding` | `Transfer-Encoding: chunked` | neither `Content-Length` nor `Transfer-Encoding` |
| HTTP/1.0 | connection ends after the response, except with `Connection: keep-alive` and a known length | like `server.jdk` | connection always ends after the response |
| version other than HTTP/1.x, for example `HTTP/9.9` | is treated like HTTP/1.1 | 505 | 505 |
| `Expect` with a value other than `100-continue` | is ignored | 417 | is ignored |
| `Expect: 100-continue`, the application does not read the body | sends `100 Continue` and reads the body | response with `Connection: close` | response with `Connection: close` |
| Trailers after the last chunk | 500 | are ignored | are ignored |
| invalid chunk size | 400 | 400 | connection is closed without a response |
| Header across several lines (obs-fold) | is joined | 400 | is joined |
| `OPTIONS *` | 404 | 400 | 400 |
| `CONNECT` | connection is closed without a response | 405 | 400 |

If a `Content-Length` announces a body that is too large, 413 comes on all transports only when the body has arrived or `sjrws.request.timeout` expires. It is read up to a limit, so that the client sees the response.

If the application does not read the body of a request, the core skips it up to twice `sjrws.max.entity.size`, at most 4 MiB. If it is larger, the response carries `Connection: close`, so that the client does not use the connection for the next request. This applies to every status. If the response begins before it is complete (more than 8 KiB or a `StreamingOutput`), and the application has not read anything of the body until then, `Connection: close` comes without skipping, because the application could still read it.

After a response with `Connection: close`, Netty, Jetty and Servlet keep reading what the client still sends and discard it: until the request is complete, the client closes, the time for the request expires or 64 MiB have been read. So the client gets the response immediately and can finish sending. Jetty and Servlet end a response without a length before that and afterwards only read as long as the client sends without a pause. The web server of the JDK closes the connection with the response, so the core discards the rest there before the response: it only comes when the client is finished. If the client sends more or for longer, the connection is reset, and it only sees the response if it reads it despite the failed sending.

In a servlet container, whatever the container does applies.

The virtual threads for requests need no platform threads of their own. The following ones are started by the respective web server, and `stop()` ends them:

| Transport | Platform threads | What for |
|---|---|---|
| `server.jdk` | `HTTP-Dispatcher` | accepts connections and waits for requests |
| | `idle-timeout-task`, `req-rsp-timeout-task` | timers of the JDK for unused connections and for `sjrws.request.timeout` |
| `server.jetty` | `Scheduler-…` | timeouts of Jetty |
| | `jetty-virtual-thread-pool-keepalive` | belongs to the thread pool of Jetty |
| `server.netty` | `sjrws-netty-…` | the two I/O threads, or as many as `sjrws.netty.threads` says |

The server does not keep the JVM alive: `SeBootstrap` and the whiteboard start it in a virtual thread, so the threads of the web server are daemons. How the main program waits, and all other threads, are described under [Threads and limits](./threads).

## Client

```java
public final class MyClientTransport implements ClientTransport {
	@Override
	public String name() { return "my"; }

	@Override
	public Connector connect(ClientOptions options) { … }
}
```

`Connector.send` transmits a request, waits for the headers and returns the body as a stream. It must not follow redirects, must not store cookies and must check certificate and host name. The transport is selected with `sjrws.client.transport`. If it disappears in OSGi, the client closes all its connections before the service is returned. The transport does not have to manage them itself.

If a server responds without reading the body and resets the connection, the sending fails. The transports Apache and Netty then read the response and return it. The HTTP clients of the JDK and of Jetty discard a response that they have not yet read at the time of the failure: there it stays with the `ProcessingException`.

The module `client.tests` contains the tests that every client transport must pass.
