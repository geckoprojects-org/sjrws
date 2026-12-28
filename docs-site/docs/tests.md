# Compatibility and tests

The code is compiled against Jakarta REST 4.0. The same bundles also run with 5.0, which is not final yet (checked with Milestone 2).

| Test | JDK | Jetty | Netty | Servlet |
|---|---|---|---|---|
| Own tests without OSGi | ✓ | ✓ | ✓ | ✓ |
| Own tests in OSGi | ✓ | ✓ | ✓ | ✓ |
| OSGi TCK 151 | ✓ | ✓ | ✓ | ✓ |
| Jakarta REST TCK 4.0 | ✓ | ✓ | ✓ | ✓ |
| Jakarta REST TCK 5.0-M2 | ✓ | | | |

## Scope of the TCKs

| | Jakarta REST 4.0.1 | Jakarta REST 5.0-M2 | OSGi 151 |
|---|---|---|---|
| Tests included | 2804 | 2875 | 58 |
| Executed | 2662 | 2666 | 58 |
| Excluded: JAXB | 94 | 97 | |
| Excluded: servlet container | 40 | 45 | |
| Excluded: user management | 7 | 7 | |
| Excluded: CDI and Bean Validation | | 59 | |
| Disabled in the TCK itself | 128 | 0 | |
| Skipped because a prerequisite is missing | | | 1 to 2 |

One test of both REST TCKs has a return value and is therefore never executed by JUnit. In the OSGi TCK the test of the session isolation is omitted without a servlet container, and one requires the capability `osgi.contract`, which the API of Jakarta REST does not have.

For the Servlet column the Jakarta REST TCK runs with `-Dtck.transport=servlet` against `RestServlet` in a Jetty that the tests of `server.servlet` start. The 40 tests of the TCK that presuppose a servlet container with `web.xml` and user management stay excluded there as well. The own tests in OSGi and the OSGi TCK run in the Servlet Whiteboard of Apache Felix HTTP, there also with several `HttpServiceRuntime`, a foreign servlet on `/*` and client certificates that the container checks.

Because of the excluded tests SJRWS is not certified as compliant with Jakarta REST.

```sh
mvn verify                                  # build, own tests with and without OSGi
mvn verify -Ptck                            # plus OSGi TCK and Jakarta REST TCK 4
mvn verify -Ptck,tck5                       # with Jakarta REST 5
mvn verify -Ptck -Dtck.transport=netty -Dtck.client=apache   # with other transports
mvn verify -Ptck -Dtck.transport=servlet    # Jakarta REST TCK in the servlet container
```

## Differences from the Jersey-based whiteboard

- If a filter or feature fails, the application is locked. Other extensions fail individually, see [Troubleshooting](./troubleshooting).
- A resource without `@Path` appears among the failed resources.
- A name binding on a superclass or an interface of the resource also applies to the derived class. The specification does not inherit annotations on classes, so a filter would then silently not run.
- A parameter whose type cannot be created from a string is written to the log as a warning already when the application is set up, and not only at the request. The application starts anyway, see [Troubleshooting](./troubleshooting).
- `UriInfo.getMatchedResourceTemplate()` begins in the whiteboard with the path from `osgi.jakartars.application.base`.
- **Type of the response without a default.** If both `@Produces` and the `Accept` header of the request allow every type (also: `@Produces` without a value, no `Accept`), the specification names `application/octet-stream`. Jersey instead takes the type of the first matching writer. SJRWS takes the type of the writers only if it is unambiguous: a `String` becomes `text/plain`, also in an error response. If the writers can write the entity in several formats, for example JSON and XML, it stays at `application/octet-stream`. What is reliable with every implementation is to name the formats in `@Produces`, the preferred one with the highest `qs`, and to give responses that you build yourself a `type(...)`.
- `AbstractBinder` and other classes from Jersey and HK2 do not exist. For `@Context` a [`ContextValueProvider`](./json#custom-types-for-context) replaces them.
- The PIDs `JakartarsWhiteboardComponent` and `JakartarsServletWhiteboardRuntimeComponent` have no effect, see [Whiteboard](./osgi).

## Not supported

- CDI and Bean Validation
- JAXB. XML is available as `Source`, provided the module `java.xml` is present
- `ClientBuilder.hostnameVerifier`
