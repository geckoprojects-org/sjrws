#!/bin/bash
# Small and large bodies and event streams, for 1 to 2000 connections. SJRWS and the whiteboard on Jersey run in the
# same Jetty here (Servlet Whiteboard of Felix), SJRWS also with its own transports. At the end every server is
# stopped bundle by bundle, and what is left of threads, sockets, memory and services is reported.
# Usage: ./matrix.sh [stacks] [connections] [seconds]
#   ./matrix.sh "sjrws-servlet jersey-servlet" "1 16 200 2000" 8
# MODE=soak MINUTES=60 ./matrix.sh sjrws-jdk: all cases and changes of services at the same time, for a long time.
#   Memory and threads are reported after every turn and must not grow.
# MODE=inject ./matrix.sh sjrws-jdk "1 16": what a service for @Inject costs for each request.
# MODE=client ./matrix.sh sjrws-netty "1 16 200": the clients instead of the servers, all against the same server.
#   CLIENTS (default: all) and THREADS (default: platform virtual) choose them, ROUNDS (default 3) repeats everything.
#   jersey is the Jersey client as it is, jersey-pool may keep as many connections as there are callers.
# Before that: ./run.sh once, it fills target/. SERVER_CPUS (default 8-11) and LOAD_CPUS (default 12-15) are the cores.
set -euo pipefail
cd "$(dirname "$0")"
stacks=${1:-sjrws-servlet jersey-servlet sjrws-jdk sjrws-jetty sjrws-netty} connections=${2:-1 16 200 2000} seconds=${3:-8}
server_cpus=${SERVER_CPUS:-8-11} load_cpus=${LOAD_CPUS:-12-15} options=${JAVA_OPTIONS:--Xmx512m}
mode=${MODE:-matrix} minutes=${MINUTES:-60}
clients=${CLIENTS:-jdk apache jetty netty jersey jersey-pool} threads=${THREADS:-platform virtual} rounds=${ROUNDS:-3}
work=$PWD/target/matrix port=18095
ulimit -n "$(ulimit -Hn)"
index() { sed -n "s/^\($1:[^:]*:[^:]*\)$/\1/p" ../cnf/ext/central.mvn; }
get() { # folder artifact...
	local folder=$1 artifact group name version
	shift
	for artifact in "$@"; do
		IFS=: read -r group name version <<< "$artifact"
		local file=${group//.//}/$name/$version/$name-$version.jar
		[ -f "$work/cache/$name-$version.jar" ] || cp "$HOME/.m2/repository/$file" "$work/cache/" 2> /dev/null \
			|| curl -fsS -o "$work/cache/$name-$version.jar" "https://repo.maven.apache.org/maven2/$file"
		cp "$work/cache/$name-$version.jar" "$folder"
	done
}
mkdir -p "$work/cache" "$work/classes"
mvn -q -B -f app/pom.xml package
javac -cp "target/classes/*" -d "$work/classes" launcher/*.java
cp target/classes/*.jar "$work/classes"
http=(org.apache.felix:org.apache.felix.http.jetty12:2.0.12 org.apache.felix:org.apache.felix.http.servlet-api:6.1.0)

prepare() { # stack: fills its folder
	local folder=$work/$1 transport=${1#sjrws-}
	rm -rf "$folder" && mkdir -p "$folder"
	case $1 in
	jersey-servlet)
		cp target/jersey/*.jar "$folder"
		rm "$folder"/org.apache.felix.http.* "$folder"/org.eclipse.osgitech.rest.jetty* "$folder"/asm* "$folder"/org.apache.aries.spifly*
		get "$folder" "${http[@]}" $(index 'org.apache.aries.spifly') $(index 'org.ow2.asm') \
			org.eclipse.osgi-technology.rest:org.eclipse.osgitech.rest.servlet.whiteboard:1.2.3 ;;
	*)
		cp target/sjrws/*.jar "$folder"
		rm -f "$folder"/*sjrws* "$folder/zz-app.jar"
		for module in common client client.jdk server "server.$transport" whiteboard; do
			cp "../org.gecko.sjrws.$module/generated/org.gecko.sjrws.$module.jar" "$folder"
		done
		case $transport in
		servlet) get "$folder" "${http[@]}" $(index 'org.apache.aries.spifly') $(index 'org.ow2.asm') $(index 'org.slf4j') ;;
		jetty) get "$folder" $(index 'org.eclipse.jetty' | grep -v ee11) $(index 'org.eclipse.jetty.compression') \
			$(index 'org.apache.aries.spifly') $(index 'org.ow2.asm') $(index 'org.slf4j') ;;
		netty) get "$folder" $(index 'io.netty') ;;
		esac ;;
	esac
	if [ "$mode" = inject ]; then
		get "$folder" $(index 'jakarta.inject')
		cp ../org.gecko.sjrws.inject/generated/org.gecko.sjrws.inject.jar "$folder"
	fi
	cp app/target/perf.app-1.0.0.jar "$folder/zz-app.jar"
}

cpu() { curl -s -m 20 "$url/perf/stats" | sed 's/.*cpuMs=\([0-9]*\).*/\1/'; }

measure() { # name path connections [KB of the request]
	local before after result
	before=$(cpu)
	result=$(cd "$work" && taskset -c "$load_cpus" java -Xmx2g -cp classes Load "$port" "$base$2" "$3" "$seconds" ${4:-})
	after=$(cpu)
	echo "$stack | $1 | $3 | ${result#*connections: } | server cpuMs=$((after - before))"
}

load() { (cd "$work" && taskset -c "$load_cpus" java -Xmx512m -cp classes Load "$port" "$@") | sed "s/^/$stack | load | | /"; }

soak() {
	local end=$(($(date +%s) + minutes * 60))
	while [ "$(date +%s)" -lt "$end" ]; do
		curl -s -m 5 "$url/perf/churn?rounds=20&base=$url" > /dev/null
		load "$base/perf/hello/x?q=1" 16 "$seconds" &
		local loads=($!)
		load "$base/perf/upload" 8 "$seconds" 200 & loads+=($!)
		load "$base/perf/large?kb=1024" 4 "$seconds" & loads+=($!)
		load "$base/perf/events?count=100" 16 "$seconds" & loads+=($!)
		wait "${loads[@]}" || true
		sleep 5
		echo "$stack | turn at $(date +%T) | | $(curl -s -m 20 "$url/perf/stats?gc=true" || echo 'the server is gone')"
	done
}

prepare_client() { # client: fills its folder
	local folder=$work/client-$1 artifact
	rm -rf "$folder" && mkdir -p "$folder"
	case $1 in
	jersey*)
		cp target/jersey/{aopalliance,hk2,jakarta,javassist,jersey-client,jersey-common,jersey-hk2,jersey-media-sse,jersey-server,osgi-resource}*.jar "$folder" ;;
	*)
		get "$folder" $(index 'jakarta.ws.rs')
		for artifact in common client "client.$1"; do
			cp "../org.gecko.sjrws.$artifact/generated/org.gecko.sjrws.$artifact.jar" "$folder"
		done
		case $1 in
		apache) get "$folder" $(index 'org.apache.httpcomponents.[a-z0-9]*') $(index 'org.slf4j') ;;
		jetty) get "$folder" $(index 'org.eclipse.jetty' | grep -E 'client|jetty-(http|io|util):') $(index 'org.eclipse.jetty.compression') $(index 'org.slf4j') ;;
		netty) get "$folder" $(index 'io.netty') ;;
		esac ;;
	esac
}

clients() {
	local round client kind count
	for client in $clients; do prepare_client "$client"; done
	mkdir -p "$work/client-classes"
	javac -cp "$work/cache/*" -d "$work/client-classes" client/ClientLoad.java
	# a new JVM for each, and the clients in turn, so that a change of the machine hits all of them
	for round in $(seq "$rounds"); do
		for count in $connections; do
			for kind in $threads; do
				for client in $clients; do
					local arguments=($options)
					case $client in
					jersey) ;;
					jersey-pool) arguments+=("-Dhttp.maxConnections=$count") ;;
					*) arguments+=("-Dperf.transport=$client") ;;
					esac
					taskset -c "$load_cpus" java "${arguments[@]}" -cp "$work/client-classes:$work/client-$client/*" \
						ClientLoad "$client" "$url" "$kind" "$count" "$seconds" 2>> "$work/clients.log" || echo "$client | $kind | $count | failed, see $work/clients.log"
				done
			done
		done
	done
}

cases() {
	case $mode in
	client) clients ;;
	soak) soak ;;
	inject)
		for count in $connections; do
			for _ in 1 2 3; do
				measure "without injection" /inject/plain "$count"
				measure "with injection" /inject/injected "$count"
			done
		done ;;
	*)
		for count in $connections; do
			measure "small response" "/perf/hello/x?q=1" "$count"
			measure "request of 200 KB" "/perf/upload" "$count" 200
			measure "response of 1 MB" "/perf/large?kb=1024" "$count"
			measure "stream of 100 events" "/perf/events?count=100" "$count"
		done ;;
	esac
}

server=""
trap '[ -z "$server" ] || kill "$server" 2> /dev/null' EXIT
trap 'exit 130' INT TERM HUP
echo "# $(date -Is) $(uname -m), server on cores $server_cpus, load on $load_cpus, $options, $seconds s each, load average $(cut -d' ' -f1-3 /proc/loadavg)"
for stack in $stacks; do
	prepare "$stack"
	base="" pid=org.gecko.sjrws.whiteboard configuration=(sjrws.port=$port sjrws.max.connections=4000 sjrws.max.requests=4000 sjrws.max.suspended=4000)
	if [ "$stack" = jersey-servlet ]; then
		pid=JakartarsServletWhiteboardRuntimeComponent configuration=("osgi.jakartars.whiteboard.name=perf")
	fi
	url=http://127.0.0.1:$port$base
	rm -rf "$work/felix" "$work/release"
	(cd "$work" && exec taskset -c "$server_cpus" java $options -Dperf.storage="$work/felix" -Dperf.release="$work/release" -Dperf.inject=$([ "$mode" = inject ] && echo true || echo false) \
		-Dorg.apache.felix.http.host=127.0.0.1 -Dorg.osgi.service.http.port=$port -Dorg.apache.felix.http.jetty.maxThreads=${JETTY_THREADS:-200} \
		-cp 'classes:classes/*' Launcher "$stack" "$pid" "${configuration[@]}") > "$work/$stack.log" 2>&1 &
	server=$!
	for _ in $(seq 400); do curl -sf -m 5 "$url/perf/hello/x" > /dev/null && break; sleep 0.05; done
	curl -sf -m 5 "$url/perf/hello/x" > /dev/null || { echo "$stack does not answer, see $work/$stack.log"; kill "$server"; server=""; continue; }
	(cd "$work" && taskset -c "$load_cpus" java -cp classes Load "$port" "$base/perf/hello/x" 16 "$seconds" > /dev/null)
	echo "$stack | start | | $(curl -s -m 20 "$url/perf/stats?gc=true")"
	cases
	echo "$stack | end | | $(curl -s -m 20 "$url/perf/stats?gc=true" || echo 'the server is gone')"
	touch "$work/release"
	wait "$server" || true
	server=""
	sed -n "s/^released: /$stack | release | | /p" "$work/$stack.log"
done
