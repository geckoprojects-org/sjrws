# Getting started

SJRWS needs Java 25. The groupId is `org.geckoprojects.sjrws`, all artifactIds start with `org.gecko.sjrws`.

## Which modules do I need?

| Task | Modules |
|---|---|
| Client only | `client.jdk` or another [client transport](./configuration#transports) |
| Server only | `server` and a transport |
| OSGi whiteboard | `whiteboard` and a transport, the client with `client.jdk` is included |
| JSON | additionally `json.nano` or `json.b` |
| EMF objects in OSGi | additionally [`codec`](./json#emf) |
| OSGi services with `@Inject` | additionally [`inject`](./inject) |

| Transport | When |
|---|---|
| `server.jdk` | the normal case, without further dependencies |
| `server.jetty` | Jetty is already present |
| `server.netty` | Netty is already present |
| `server.servlet` | in an existing servlet container |

`common` always comes along automatically.

## Server

```xml
<dependency>
  <groupId>org.geckoprojects.sjrws</groupId>
  <artifactId>org.gecko.sjrws.server.jdk</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```java
@Path("hello")
public class Hello {
	@GET
	public String get() {
		return "Hallo";
	}
}

public class App extends Application {
	@Override
	public Set<Class<?>> getClasses() {
		return Set.of(Hello.class);
	}
}

SeBootstrap.Instance server = SeBootstrap.start(App.class).toCompletableFuture().join();
// the server does not keep the JVM alive, so the main thread waits until the program is ended
Thread.currentThread().join();
```

The server is now available at `http://localhost:8080/hello`, but only from the same computer. How to change that is described under [Configuration](./configuration).

## Client

```java
try (Client client = ClientBuilder.newClient()) {
	String text = client.target("http://localhost:8080/hello").request().get(String.class);
}
```

A `Client` keeps its connections open. It is best to have one of them for the whole application.

## Servlet container

In the container, `RestServlet` takes the role of the server:

```xml
<servlet>
  <servlet-name>rest</servlet-name>
  <servlet-class>org.gecko.sjrws.server.servlet.RestServlet</servlet-class>
  <init-param>
    <param-name>jakarta.ws.rs.Application</param-name>
    <param-value>com.example.App</param-value>
  </init-param>
  <async-supported>true</async-supported>
</servlet>
<servlet-mapping>
  <servlet-name>rest</servlet-name>
  <url-pattern>/api/*</url-pattern>
</servlet-mapping>
```
