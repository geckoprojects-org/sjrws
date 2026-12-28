#!/bin/bash
# Writes an SBOM (CycloneDX) to the standard output: the bundles of SJRWS and everything they need at
# run time. The list is the index of the bnd workspace library, which the build has to have written:
#   ./gradlew :org.gecko.sjrws.library.workspace:jar && ci/sbom.sh > bom.json
set -euo pipefail
jar=$(cd "$(dirname "$0")/.." && pwd)/org.gecko.sjrws.library.workspace/generated/org.gecko.sjrws.library.workspace.jar
[ -f "$jar" ] || { echo "$jar is missing, build it first" >&2; exit 1; }
printf '{\n  "bomFormat": "CycloneDX",\n  "specVersion": "1.5",\n  "version": 1,\n  "components": ['
sep=
while IFS=: read -r group artifact version; do
    [ -n "$version" ] || continue
    printf '%s\n    {"type": "library", "group": "%s", "name": "%s", "version": "%s", "purl": "pkg:maven/%s/%s@%s"}' \
        "$sep" "$group" "$artifact" "$version" "$group" "$artifact" "$version"
    sep=,
done < <(unzip -p "$jar" template/geckoSJRWS.maven)
printf '\n  ]\n}\n'
