#!/bin/bash
# Compares SJRWS with the OSGi whiteboard on Jersey, in containers with little memory and few processors.
# Usage: ./run.sh [memory] [cpus], for example ./run.sh 96m 0.5
# For a real device without containers see device.sh.
# Needs Java 25, Maven and podman or docker. Before that: mvn package -DskipTests in the parent folder.
set -euo pipefail
cd "$(dirname "$0")"
memory=${1:-128m} cpus=${2:-1} image=docker.io/library/eclipse-temurin:25-jre-noble
options=${JAVA_OPTIONS:--Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:+ExitOnOutOfMemoryError}
engine=$(command -v podman || command -v docker)
work=$PWD/target
rm -rf "$work" && mkdir -p "$work"/{sjrws,jersey,classes}

mvn -q -B -f app/pom.xml package
get() { mvn -q -B dependency:copy -Dartifact="$1" -DoutputDirectory="$2"; }
get org.apache.felix:org.apache.felix.framework:8.1.0 "$work/classes"
mvn -q -B -f jersey/pom.xml dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory="$work/all"
# only what the whiteboard needs at run time, the Jetty bundle of Felix embeds Jetty
(cd "$work/all" && cp asm* aopalliance* hk2* jakarta.activation* jakarta.annotation* jakarta.inject* jakarta.validation* \
	jakarta.ws* jakarta.xml* javassist* jersey* org.apache.aries* org.apache.felix.configadmin* org.apache.felix.http.jetty* \
	org.apache.felix.http.servlet* org.apache.felix.scr* org.eclipse* org.osgi.service.[cj]* osgi-resource* slf4j* "$work/jersey")
for artifact in org.osgi:org.osgi.util.promise:1.3.0 org.osgi:org.osgi.util.function:1.2.0; do
	get $artifact "$work/jersey"
	get $artifact "$work/sjrws"
done
get jakarta.ws.rs:jakarta.ws.rs-api:4.0.0 "$work/sjrws"
get org.osgi:org.osgi.service.component:1.5.1 "$work/sjrws"
cp "$work"/all/org.apache.felix.configadmin* "$work"/all/org.apache.felix.scr* "$work/sjrws"
for module in common client client.jdk server server.jdk whiteboard; do
	cp ../org.eclipse.osgitech.sjrws.$module/target/org.eclipse.osgitech.sjrws.$module-*[TS0-9].jar "$work/sjrws"
done
cp app/target/perf.app-1.0.0.jar "$work/sjrws/zz-app.jar"
cp app/target/perf.app-1.0.0.jar "$work/jersey/zz-app.jar"
javac -cp "$work/classes/*" -d "$work/classes" launcher/*.java

measure() { # stack port base configuration...
	local stack=$1 url=http://localhost:$2$3 name=sjrws-performance-$1
	shift 3
	echo "== $stack: $(ls "$work/$stack" | wc -l) bundles, $(du -ck "$work/$stack"/*.jar | tail -n 1 | cut -f 1) KB, $memory, $cpus processors"
	$engine run -d --rm --name "$name" --network=host --memory="$memory" --memory-swap="$memory" --cpus="$cpus" \
		-v "$work:/perf:ro" -w /perf $image java $options -cp 'classes:classes/*' Launcher "$stack" "$@" > /dev/null
	for _ in $(seq 600); do curl -sf -m 5 "$url/perf/hello/x" > /dev/null && break; sleep 0.05; done
	echo "start: $(curl -s -m 20 "$url/perf/stats?gc=true")"
	local port=${url#http://localhost:}; port=${port%%/*}
	java -cp "$work/classes" Load "$port" "${url#*:$port}/perf/hello/x?q=1" 16 6 > /dev/null
	java -cp "$work/classes" Load "$port" "${url#*:$port}/perf/hello/x?q=1" 32 8
	java -cp "$work/classes" Load "$port" "${url#*:$port}/perf/hello/x?q=1" 200 5
	java -cp "$work/classes" Load "$port" "${url#*:$port}/perf/slow" 60 3
	echo "end: $(curl -s -m 20 "$url/perf/stats?gc=true" || echo 'the server is gone')"
	$engine stop -t 3 "$name" > /dev/null 2>&1 || true
}
measure sjrws 18091 "" org.eclipse.osgitech.sjrws.whiteboard sjrws.port=18091
measure jersey 18092 /rest JakartarsWhiteboardComponent jersey.port=18092
