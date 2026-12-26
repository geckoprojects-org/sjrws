#!/bin/bash
# Runs Maven, which is not installed on the Jenkins agents. The first call downloads a fixed version
# and checks it. It stays in .m2, which the pipeline does not clean. Needs a JDK, curl and tar.
set -euo pipefail
version=3.9.12
sha512=0a1be79f02466533fc1a80abbef8796e4f737c46c6574ede5658b110899942a94db634477dfd3745501c80aef9aac0d4f841d38574373f7e2d24cce89d694f70
dir=$(cd "$(dirname "$0")/.." && pwd)/.m2/apache-maven-$version
if [ ! -x "$dir/bin/mvn" ]; then
    tmp=$dir.tmp
    rm -rf "$tmp" && mkdir -p "$tmp"
    curl -fsSL --retry 3 -o "$tmp/maven.tar.gz" \
        "https://repo1.maven.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.tar.gz"
    echo "$sha512  $tmp/maven.tar.gz" | sha512sum -c - >&2
    tar -xzf "$tmp/maven.tar.gz" -C "$tmp"
    rm -rf "$dir" && mv "$tmp/apache-maven-$version" "$dir"
    rm -rf "$tmp"
fi
exec "$dir/bin/mvn" "$@"
