# Troubleshooting

SJRWS says what does not work and why. Every error is written to the log once when it occurs, and once more when it is fixed.

```
The extension "auth" (service 87, bundle com.example.auth) is not available:
it cannot be set up: java.lang.NoClassDefFoundError: com/example/Token
The application "portal" (service 60, bundle com.example.portal) is not available:
it is locked, because it would run without the extension "auth" ...
```

| Level | Meaning |
|---|---|
| `ERROR` | An application is locked, or the server cannot start |
| `WARNING` | A service is faulty, for example an invalid filter or a duplicate name |
| `INFO` | Something is still missing, for example a required extension. At startup this is often only temporary |

Errors in individual requests do not stay invisible either:

| Situation | In the log |
|---|---|
| Unexpected error, response 500 | `ERROR` with the ID that is also in the `X-Error-Id` header of the response. This also applies when an `ExceptionMapper` itself fails |
| A method fails after its response has already been sent, for example after `AsyncResponse.resume` | `WARNING` with the method. The client learns nothing about it |
| An event stream breaks off because an event or the headers cannot be written | `WARNING` with the method. A client that ends the connection is not an error and is only logged at `DEBUG` |
| A `CompletionCallback` or `ConnectionCallback` fails | `WARNING`. The remaining callbacks run, and the request is still completed in full |
| `server.netty` closes connections because the memory outside the heap is used up | `WARNING`, once a minute at most. Allow more with `-XX:MaxDirectMemorySize`, which is as much as the heap by default, or fewer connections with `sjrws.max.connections` |

A parameter with `@QueryParam`, `@PathParam`, `@HeaderParam`, `@CookieParam`, `@MatrixParam` or `@FormParam` whose type has no conversion from a string is an error of the application. It is written to the log as a warning as soon as the application is set up, with type, annotation and method. The application starts anyway, because a `ParamConverterProvider` can still arrive later; in the OSGi whiteboard the specification requires this. Until then, requests that need the parameter get status 500 with an error ID.

## Locked applications

If a `ContainerRequestFilter`, `DynamicFeature` or `Feature` cannot be used, SJRWS locks the applications it is intended for. The reason does not matter: the extension cannot be set up, its service cannot be obtained, an extension it requires with its own `osgi.jakartars.extension.select` is missing, or another service with a higher ranking has the same `osgi.jakartars.name`. Otherwise an application would be reachable without its authentication. It responds with 404 until the extension can be used or is removed. Other applications keep running.

Other extensions, for example a `MessageBodyWriter`, fail individually.

If setting up an application fails, SJRWS looks for the service that causes it and reports exactly that one. To do so, it sets up the application on a trial basis with more and more of its services. Extensions and the application itself are called several times in the process, but only in the error case. The other applications and the default application keep running without the faulty service. It is tried again when an extension or one of the services involved changes.

If a filter is missing entirely because its bundle is not installed, SJRWS cannot know that. Therefore an application should require its filters:

```java
@JakartarsExtensionSelect("(osgi.jakartars.name=auth)")
```

If the filter in `osgi.jakartars.application.select` itself is invalid, it is unknown which application was meant. Then nothing is locked, and there is only a warning.

## Reading errors in the program

The `JakartarsServiceRuntime` supplies all errors as DTOs. The specification only provides a number as the reason, SJRWS adds a text:

```java
for (FailedResourceDTO failed : runtime.getRuntimeDTO().failedResourceDTOs) {
	if (failed instanceof FailedResourceMessageDTO details) {
		System.out.println(details.name + ": " + details.message);
	}
}
```

The classes `FailedApplicationMessageDTO`, `FailedExtensionMessageDTO` and `FailedResourceMessageDTO` are in the package `org.gecko.sjrws.runtime.dto`. Callers from outside do not see these texts.
