# SJRWS: Small Jakarta RESTful Web Services

[Deutsch](README.de.md)

A small implementation of Jakarta REST: client, server and OSGi whiteboard. Without Jersey and HK2, with and without OSGi, also for the Raspberry Pi.

- Jakarta REST 4.0, also runs with 5.0 (checked with milestone 2)
- OSGi Jakarta REST Whiteboard (Compendium, chapter 151), with extensions for named clients
- four transports for the server (JDK, Jetty, Netty, Servlet) and four for the client (JDK, Apache, Jetty, Netty)
- optional: JSON, OSGi services with `@Inject`, EMF with Eclipse Fennec Codec
- Java 25, one virtual thread for each request
- secure by default: loopback only, limits for everything a client can send

```java
SeBootstrap.start(App.class).toCompletableFuture().join();
Thread.currentThread().join();
```

## Documentation

The documentation is in [`docs-site/docs`](docs-site/docs), in English and in German (`de`). The best place to start is [Getting started](docs-site/docs/getting-started.md). To read it locally: `cd docs-site && npm ci && npm run docs:dev`.

The requirements are in [`docs/requirements.md`](docs/requirements.md) (German), the reasons for decisions in the [issues](https://github.com/geckoprojects-org/sjrws/issues?q=label%3Adecision).

## Building

```sh
./gradlew build                            # bundles, own tests with and without OSGi, OSGi TCK
./gradlew :org.gecko.sjrws.tck.rest:tck    # the Jakarta REST TCK
performance/run.sh                         # comparison with the whiteboard based on Jersey
```

The build is a [bnd workspace](https://bnd.bndtools.org) driven by Gradle and needs only Java 25. More calls, for example for the other transports and for the module for Fennec Codec, are in [Tests and conformance](docs-site/docs/tests.md). The former Maven build is kept on the branch `maven` and is not maintained.

## License

[Eclipse Public License 2.0](LICENSE)
