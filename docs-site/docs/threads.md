# Threads and limits

This page lists the threads of SJRWS: who starts them, when they end, where you can pass an executor of your own, and which setting limits what. The names are the ones you see in a thread dump.

## In short

- **Every request has its own virtual thread.** It is created with the request and ends with it. There is no pool, so there is no pool size to configure.
- **The number of requests is limited, not the number of threads.** `sjrws.max.requests` is the most important setting.
- **Platform threads are few and constant.** Their number does not grow with the load: the web server has one to three, and the JVM adds one for each processor to run the virtual threads.
- **An `ExecutorService` can be passed to the client**, for the asynchronous calls of the application. The server has none.

## Server

### Threads for requests

```mermaid
flowchart LR
    net["Connections"] --> io["Thread of the web server<br/>(platform)"]
    io -->|"one per request"| v1["sjrws-0<br/>(virtual)"]
    io --> v2["sjrws-1<br/>(virtual)"]
    io --> v3["sjrws-2<br/>(virtual)"]
    v1 --> lim["RequestLimiter<br/>sjrws.max.requests"]
    v2 --> lim
    v3 --> lim
    lim --> app["filters, resource method,<br/>response"]
```

The virtual thread does everything: it reads the body, runs filters and the resource method and writes the response. If it waits, for example for a database, it occupies no platform thread. The JVM runs virtual threads on carrier threads (`ForkJoinPool-1-worker-…`), by default as many as there are processors. This is a matter of the JVM and not of SJRWS, the system property is `jdk.virtualThreadScheduler.parallelism`.

In a servlet container (`server.servlet`) the container decides which thread handles a request. SJRWS starts none for it.

### Platform threads per transport

| Transport | Thread | What for |
|---|---|---|
| `server.jdk` | `HTTP-Dispatcher` | accepts connections and waits for requests |
| | `idle-timeout-task`, `req-rsp-timeout-task` | timers of the JDK for unused connections and for `sjrws.request.timeout` |
| `server.jetty` | `Scheduler-…` | timeouts of Jetty |
| | `jetty-virtual-thread-pool-keepalive` | belongs to the thread pool of Jetty |
| `server.netty` | `sjrws-netty-…` | the two I/O threads, or as many as `sjrws.netty.threads` says |
| `server.servlet` | none | the container has its own |

They are started with the server and end with `stop()`.

### Virtual threads for other work

| Thread | Who starts it | How long |
|---|---|---|
| `sjrws-watchdog` | `server.jdk` and `server.jetty`, one per server | as long as the server runs. Ends what a client delays for too long |
| thread of the `UpdateWorker` | the whiteboard | only during an update after a change of services |
| `sjrws-whiteboard-retry` | the whiteboard | only if the server could not be started, until the next attempt |

### Requests which wait without a thread

A method with `@Suspended AsyncResponse` or `CompletionStage` and an event stream give their thread back as soon as the method returns. The response is written later by the thread which calls `resume` or delivers the result. **Which thread that is, the application decides**, and it is also the place for an executor of your own:

```java
@GET
public CompletionStage<Report> report() {
	return CompletableFuture.supplyAsync(this::compute, executor);
}
```

The common timeout `sjrws.suspend.timeout` needs no thread of its own. All requests wait equally long, so the oldest one always expires first, and one timer for that one is enough.

### Does the server keep the JVM alive?

No. `SeBootstrap` starts the server in a virtual thread, so all its threads are daemons. A program whose `main` method returns after the start ends at once, and the server with it. Therefore the main thread has to wait:

```java
SeBootstrap.start(App.class).toCompletableFuture().join();
Thread.currentThread().join();
```

In OSGi the framework keeps the JVM alive.

## Client

| Thread | Who starts it | What for |
|---|---|---|
| the thread of the caller | the application | synchronous calls run there, including filters and reading the entity |
| `sjrws-client-…` (virtual) | the client, one per task | asynchronous calls without an executor of your own, entities which are sent as a stream, internal work |
| `sjrws-client-timeouts` (virtual) | the client | only as long as there are responses to monitor |
| `sjrws-sse` (virtual) | `SseEventSource` | from `open()` to `close()`, one per source |
| `sjrws-client-retire` (virtual) | the client | only if a replaced client still has running calls, at most `sjrws.client.shutdown.timeout` |

In addition there are the threads of the HTTP client. They are created with the first request and end when the client is closed:

| Transport | Platform threads | Further virtual threads |
|---|---|---|
| `client.jdk` | `HttpClient-…-SelectorManager` | |
| `client.apache` | none, the caller sends and reads itself | `sjrws-client-apache-timeouts` while requests run, `sjrws-client-apache-lookup` while a name is resolved, `sjrws-client-apache-idle` while there are connections |
| `client.jetty` | `sjrws-client-jetty-scheduler-…`, `jetty-virtual-thread-pool-keepalive` | for the events of the connections |
| `client.netty` | `sjrws-client-netty-…`, one for all connections | `sjrws-client-netty-lookup` while a name is resolved |

The two threads of `client.jetty` are no daemons if the first request comes from an ordinary thread: a client that is not closed then keeps the JVM alive.

## Passing an executor

| Where | What it runs | What it does not run |
|---|---|---|
| `ClientBuilder.executorService(...)` | the asynchronous calls of the application: `async()`, `rx()`, `submit()`, one task per call | the internal work of the client. It may therefore be small, even a single thread does not block the client |
| `ClientBuilder.scheduledExecutorService(...)` | nothing: it is accepted because the API demands it. Waiting happens in virtual threads | |
| result of a resource method (`CompletionStage`, `AsyncResponse`) | whatever the application gives to it | receiving the request and the filters before the method |
| server | cannot be passed. Use `sjrws.max.requests` to limit the load | |

SJRWS never shuts down an executor you passed. Without one, asynchronous calls run in one virtual thread each, without a limit. If many calls are started at the same time and the other side must be spared, pass an executor with a fixed number of threads.

## Limiting resources or granting more

### Server

| Setting | Default | What it limits | Lower it | Raise it |
|---|---|---|---|---|
| `sjrws.max.requests` | `64` | requests which are handled at the same time, and so virtual threads, bodies and results in the heap | less memory; clients get 503 earlier | more requests which wait for something else, for example a database |
| `sjrws.application.max.requests` | none | the same for a single application | a slow application leaves room for the others | |
| `sjrws.max.suspended` | `64` | requests waiting without a thread and event streams, together | fewer open connections | many event streams or long polling. Raise `sjrws.max.connections` as well |
| `sjrws.max.connections` | `256` | open connections, that is sockets and their buffers | less memory for buffers | many clients which keep their connection |
| `sjrws.max.entity.size` | 1 MiB | the largest body, and with it the memory per request | less memory | uploads. Read them as `InputStream` |
| `sjrws.netty.threads` | `2`, `1` with one processor | I/O threads of `server.netty` | one platform thread less | if these threads occupy their processors completely |
| `sjrws.request.timeout`, `sjrws.idle.timeout`, `sjrws.suspend.timeout` | 30 s, 30 s, 60 s | how long a client may occupy one of these places | places become free earlier | slow lines, long polling |

The largest number of virtual threads for requests is `sjrws.max.requests` plus those which are just being refused: a request beyond the limit waits up to one second for a place and then gets 503 with `Retry-After: 1`. In the heap there are at most about `sjrws.max.requests` × `sjrws.max.entity.size` bytes of request bodies.

Long computation is not a case for a higher limit: it needs processors, and more requests at the same time only make each one slower.

### Client

| Setting | Default | What it limits |
|---|---|---|
| `sjrws.client.max.entity.size` | 8 MiB | what is collected in memory per response |
| `sjrws.client.connect.timeout`, `sjrws.client.read.timeout` | 10 s, 30 s | how long a call occupies its thread when the server is silent |
| `sjrws.client.total.timeout` | none | the whole call |
| `sjrws.client.min.data.rate` | 256 bytes/s | servers which send very slowly |
| executor of your own | none | asynchronous calls at the same time |

The client has no limit for connections. As many are open as calls run at the same time.

A response which the application reads as a stream is received ahead of the reader only up to a limit, so a slow reader slows down the server instead of filling the memory. With `client.netty` these are 64 KB, plus one read of at most 64 KB.

All settings with their ranges are described under [Configuration](./configuration), recommended values for a Raspberry Pi under [Resource consumption](./resources#settings-for-small-devices).
