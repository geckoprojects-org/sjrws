# Service dynamics

In OSGi, every service can come and go at any time. You can rely on the following:

1. When `unregister()` returns, the endpoint accepts no new requests for the service.
2. Running requests are completed. Unregistering waits for that, but at most `sjrws.shutdown.timeout` seconds, five if nothing is set. After that, the service is released as soon as the last request is finished.
3. Open event streams (SSE) and suspended responses of the service are ended, they do not hold up unregistering. An extension is used by every request of its application, so unregistering one ends all streams of the application that began while it was registered. Clients connect again, as `SseEventSource` and browsers do on their own.
4. Every service that was obtained is returned exactly once. A service that belongs to no application is obtained only once, to learn its class. After that, a component that is only activated when it is obtained is left alone.
5. If a service requires an extension, it never runs without it.
6. A change affects only the applications the service belongs to. An open event stream blocks neither the rebuild nor other requests.
7. The exchange is atomic: a request sees either the old or the new state.

When the whiteboard stops, one common deadline applies to all services: the server waits `sjrws.shutdown.timeout` seconds for running requests, and stopping as a whole takes at most twice as long. Services that a request still uses at that point are returned by the framework.

### In the Servlet Whiteboard

With `server.servlet`, every application has its own servlet in the container, except with `sjrws.session.shared`. When a resource or extension comes or goes, the servlet stays, and everything said above applies. But when a whole application is unregistered, SJRWS unregisters its servlet, and in the container there is a moment between the mapping of a request and its invocation: a request to exactly this application that falls into this moment gets the status 500 instead of 404 from Apache Felix HTTP. In the test with eight callers and 25 unregistered applications, it hit one or two of about 1500 requests in every fifth run. Other applications are not affected, and the request was for an application that no longer exists. The response carries no `X-Error-Id` header, which distinguishes it from an error of the application.

## Quiet start

At startup, many services register shortly after one another. The whiteboard collects changes while it is working and processes them together. The `JakartarsServiceRuntime` changes only when something has really changed.

To keep it that way, a few rules in your own components help:

- `configurationPolicy = REQUIRE` for everything that expects a configuration, even if it may be empty. With `OPTIONAL`, the component starts first without and then once more with the configuration.
- Mandatory references where something is needed. Optional references lead to intermediate states.
- `ReferencePolicyOption.GREEDY` only if switching to a better service is worth the reactivation.
