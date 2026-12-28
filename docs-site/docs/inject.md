# OSGi services with @Inject

Resources and extensions that are OSGi services themselves use `@Reference`. For classes that SJRWS creates, for example from `Application.getClasses()`, there is the bundle `org.gecko.sjrws.inject`. It needs only `jakarta.inject-api` and is not a CDI container.

```java
@Path("rooms")
public class RoomResource {

	@Inject
	RoomService rooms;

	@Inject
	@Named("(language=de)")
	TextService texts;

	@Inject
	Optional<AuditService> audit;

	@GET
	public String get() {
		return texts.translate(rooms.first());
	}
}
```

- `@Inject` works on fields, on methods with one parameter and on one constructor.
- `@Named` contains an OSGi filter. Without a filter, the service with the highest ranking wins.
- `Optional` allows the service to be missing.
- Not included are scopes, events, producers, interceptors and `Provider<T>`.

## Lifetime

SJRWS obtains the service on first use in the request and returns it as soon as the response is complete, also after errors, timeouts and aborted connections. Every request gets its own instance of services with prototype scope. Nothing is held between requests.

This has a price for Declarative Services components that are not `immediate` and that nobody else uses: they are activated with every request and deactivated again afterwards. If activation is expensive, `immediate = true` on the component helps, or a resource as an OSGi service with `@Reference` that holds the service as long as it lives itself.

Filters, interceptors and other providers exist only once for all requests. They get a proxy that uses the service of the current request. That is why the type must be an interface there. `Optional` is a class and does not work there: the application then does not start, and the message names the place. In a provider, you inject the interface of the service itself; if the service is missing, the request ends with 503. `Optional` is reserved for the classes that are created anew for every request.

If a service is unregistered during a request, nobody waits for the end of this request. If that is required, a resource as an OSGi service is the better choice.

## When something is missing

| Situation | Behavior |
|---|---|
| The service is missing at the moment | Status 503 for requests that need it, plus a warning in the log. As soon as it is there, things continue without a restart |
| The service of a filter is missing | Status 503. No request gets through unchecked |
| The injection is never possible, for example because of a wrong filter | The application is locked, the reason is in the DTO and in the log |
| The bundle `inject` is missing | The application is locked until it is there |

So that an application waits for the bundle at startup without an error message, it requires it: `osgi.jakartars.extension.select=(osgi.jakartars.name=sjrws.inject)`.

Without OSGi or with another mechanism, you can implement `InjectionProvider` from `org.gecko.sjrws.spi` yourself and register it like any other provider.
