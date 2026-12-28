# Contributing

[Deutsch](CONTRIBUTING.de.md)

Contributions are welcome. The project is licensed under the [Eclipse Public License 2.0](LICENSE).

## How it works

1. For larger changes, open an issue first and agree on the approach. Decisions with their alternatives are issues with the label `decision` in the repository.
2. Create a branch from `snapshot` and open a pull request against `snapshot`. Direct pushes to `snapshot` are not intended.
3. The pull request needs a green CI (job `verify`: build, own tests, OSGi TCK and Jakarta REST TCK).

## Rules for code

- Java 25, a bnd workspace built with Gradle. Building and testing: `./gradlew build`, see `README.md` and `docs-site/docs/tests.md`
- Every fixed defect comes with a test which shows it before the fix
- No new dependency without a decision. The goals are little memory, few threads and few bundles
- Secure by default: an insecure setting has to be set on purpose and is documented
- Every error message names cause, consequence and remedy. No details go to the outside
- Imports instead of fully qualified class names, comments in English, documentation in `docs-site/docs` in English and in `docs-site/docs/de` in German; both are changed together
- Every file carries the license header (`.licenserc.yaml`), the CI checks that

## Origin of contributions

With a contribution you confirm that you may contribute it under the EPL-2.0. Code taken over from elsewhere needs its source, authors and license and an entry in `NOTICE.md`. The project may become an Eclipse project. Then the [Eclipse Contributor Agreement](https://www.eclipse.org/legal/eca/) and the rules of the Eclipse Foundation apply as well.

## Vulnerabilities

Please do not report them as an issue or pull request, but as described in [SECURITY.md](SECURITY.md).
