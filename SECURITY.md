# Security

[Deutsch](SECURITY.de.md)

## Reporting a vulnerability

Please do **not open a public issue** for vulnerabilities. The way for confidential reports is "Report a vulnerability" on the *Security* tab of this repository (GitHub Private Vulnerability Reporting).

Helpful are: the affected version and bundles, the transport, the configuration, an example as small as possible and the impact.

What happens next:

- confirmation of receipt within 5 working days
- assessment and an answer whether and how the vulnerability is fixed
- the fix first in `snapshot`, then as a release. We agree on the publication of the details with the person who reported it

## Supported versions

As long as there is no release 1.0, only the current state of `snapshot` and the latest release are maintained.

## What belongs to the project

- all bundles `org.gecko.sjrws.*`
- the defaults: a server without further configuration must not be insecure, see `docs-site/docs/security.md`

Please report vulnerabilities in dependencies (Jetty, Netty, Apache HttpComponents, JDK) there. If such a vulnerability affects SJRWS in a particular way, we are still glad about a hint.

## Checks in the project

Every push runs through CodeQL, a check of the dependencies and an SBOM with Trivy (`.github/workflows/security.yml`). The state of the review is in `docs/review.md` (German).
