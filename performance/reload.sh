#!/bin/bash
# Services come and go while the server is under load: how long until a request sees a change, how often the
# runtime changes, and how many requests fail meanwhile. SJRWS against the whiteboard on Jersey, without containers.
# Usage: ./reload.sh [rounds] [connections]. Before that: ./run.sh once, it fills target/.
set -u
cd "$(dirname "$0")/target"
rounds=${1:-50} connections=${2:-16}
run() { # stack port base pid
	local stack=$1 port=$2 base=$3 pid=$4 url=http://127.0.0.1:$2$3 server
	rm -rf "felix-$stack"
	java -Dperf.storage="$PWD/felix-$stack" -Dorg.apache.felix.http.host=127.0.0.1 -cp 'classes:classes/*' Launcher "$stack" "$pid" \
		"$stack.port=$port" > "reload-$stack.log" 2>&1 &
	server=$!
	for _ in $(seq 1200); do curl -sf -m 5 "$url/perf/hello/x" > /dev/null && break; sleep 0.05; done
	java -cp classes Load "$port" "$base/perf/hello/x?q=1" "$connections" 5 > /dev/null
	echo "== $stack, $rounds rounds of four changes, $connections connections"
	curl -s -m 5 "$url/perf/churn?rounds=$rounds&base=$url" > /dev/null
	while :; do
		java -cp classes Load "$port" "$base/perf/hello/x?q=1" "$connections" 5
		stats=$(curl -s -m 20 "$url/perf/stats")
		case "$stats" in *"churn: running"* | "") ;; *) break ;; esac
	done
	echo "${stats##*churn: }"
	kill "$server"; wait "$server" 2> /dev/null
	rm -rf "felix-$stack"
}
run sjrws 18091 "" org.eclipse.osgitech.sjrws.whiteboard
run jersey 18092 /rest JakartarsWhiteboardComponent
