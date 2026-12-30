# Erste Schritte

SJRWS braucht Java 25. Die groupId ist `org.geckoprojects.sjrws`, alle artifactIds beginnen mit `org.gecko.sjrws`.

## Welche Module brauche ich?

| Aufgabe | Module |
|---|---|
| Nur Client | `client.jdk` oder ein anderer [Client-Transport](./configuration#transporte) |
| Nur Server | `server` und ein Transport |
| OSGi Whiteboard | `whiteboard` und ein Transport, der Client mit `client.jdk` ist dabei |
| JSON | zusätzlich `json.nano` oder `json.b` |
| EMF-Objekte in OSGi | zusätzlich [`codec`](./json#emf) |
| OSGi-Services mit `@Inject` | zusätzlich [`inject`](./inject) |

| Transport | Wann |
|---|---|
| `server.jdk` | der Normalfall, ohne weitere Abhängigkeiten |
| `server.jetty` | Jetty ist schon vorhanden |
| `server.netty` | Netty ist schon vorhanden |
| `server.servlet` | in einem bestehenden Servlet-Container |

`common` kommt immer automatisch mit.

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
// der Server hält die JVM nicht am Leben, also wartet der Hauptthread bis zum Ende des Programms
Thread.currentThread().join();
```

Der Server ist jetzt unter `http://localhost:8080/hello` erreichbar, aber nur vom selben Rechner. Wie man das ändert, steht unter [Konfiguration](./configuration).

## Client

```java
try (Client client = ClientBuilder.newClient()) {
	String text = client.target("http://localhost:8080/hello").request().get(String.class);
}
```

Ein `Client` hält seine Verbindungen offen. Am besten gibt es davon einen für die ganze Anwendung.

## Servlet-Container

Im Container übernimmt `RestServlet` die Rolle des Servers:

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
