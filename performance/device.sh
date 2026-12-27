#!/bin/bash
# Measures SJRWS against the whiteboard on Jersey on a real device, without containers, in systemd scopes
# with limits. Usage: ./device.sh [rounds]
# Prepare on a build machine: ./run.sh once (it fills target/), then copy target/classes, target/sjrws,
# target/jersey and this script into one folder on the device. The device needs a Java 25 runtime, curl,
# taskset and systemd-run --user with the cpu and memory controllers. Nothing is installed or built there.
# Everything stays in the folder, the servers listen on 127.0.0.1 only. Server and load run with a low CPU
# weight. Cores: SERVER_CPUS (default 2,3) and LOAD_CPUS (default 0,1).
set -u
cd "$(dirname "$0")"
[ -d classes ] || cd target
rounds=${1:-3} pause=${PAUSE:-30} server_cpus=${SERVER_CPUS:-2,3} load_cpus=${LOAD_CPUS:-0,1} weight=${CPU_WEIGHT:-20}
small="-Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:+ExitOnOutOfMemoryError"
server_unit="" load_unit=""

cleanup() { # stops what this script started, also after Ctrl+C or a lost connection
	[ -z "$load_unit" ] || systemctl --user stop "$load_unit.scope" 2> /dev/null
	[ -z "$server_unit" ] || systemctl --user stop "$server_unit.scope" 2> /dev/null
	rm -rf felix-sjrws felix-jersey
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

temp() { echo "$(date +%T) temp=$(($(cat /sys/class/thermal/thermal_zone0/temp 2>/dev/null || echo 0) / 1000))C load=$(cut -d' ' -f1 /proc/loadavg)"; }
load() {
	load_unit=sjrws-bench-load-$$-$RANDOM
	systemd-run --user --scope --quiet --unit="$load_unit" -p CPUWeight="$weight" \
		taskset -c "$load_cpus" java -Xmx256m -cp classes Load "$@"
	load_unit=""
}

run() { # stack memory quota cpus options
	local stack=$1 memory=$2 quota=$3 cpus=$4 options=$5 port base pid group
	if [ "$stack" = sjrws ]; then port=18091 base="" pid="org.eclipse.osgitech.sjrws.whiteboard"; else port=18092 base=/rest pid=JakartarsWhiteboardComponent; fi
	server_unit=sjrws-bench-$stack-$$-$RANDOM
	rm -rf "felix-$stack"
	echo "== $stack: $memory, CPUQuota $quota, cores $cpus | $(temp)"
	systemd-run --user --scope --quiet --unit="$server_unit" -p MemoryMax="$memory" -p MemorySwapMax=0 -p CPUQuota="$quota" \
		-p CPUWeight="$weight" taskset -c "$cpus" java $options -Dperf.storage="$PWD/felix-$stack" \
		-Dorg.apache.felix.http.host=127.0.0.1 -cp 'classes:classes/*' Launcher "$stack" "$pid" "$stack.port=$port" \
		> "server-$stack.log" 2>&1 &
	local url=http://127.0.0.1:$port$base started=$(date +%s%N)
	for _ in $(seq 1200); do curl -sf -m 5 "$url/perf/hello/x" > /dev/null && break; sleep 0.05; done
	echo "reachable after $((($(date +%s%N) - started) / 1000000)) ms"
	echo "start: $(curl -s -m 20 "$url/perf/stats?gc=true")"
	load $port "$base/perf/hello/x?q=1" 16 6 > /dev/null
	load $port "$base/perf/hello/x?q=1" 32 8
	load $port "$base/perf/hello/x?q=1" 200 5
	load $port "$base/perf/slow" 60 3
	echo "end: $(curl -s -m 20 "$url/perf/stats?gc=true" || echo 'the server is gone')"
	group=$(systemctl --user show -p ControlGroup --value "$server_unit.scope")
	if [ -n "$group" ] && [ -d "/sys/fs/cgroup$group" ]; then
		group=/sys/fs/cgroup$group
		echo "cgroup: peakKB=$(($(cat "$group/memory.peak") / 1024)) cpu_ms=$(($(sed -n 's/^usage_usec //p' "$group/cpu.stat") / 1000)) | $(temp)"
	else
		# without the scope there are no numbers, and the load results of this run do not count
		echo "cgroup: the server was ended, most likely by the memory limit | $(temp)"
	fi
	systemctl --user stop "$server_unit.scope" 2> /dev/null
	systemctl --user reset-failed "$server_unit.scope" 2> /dev/null
	wait
	server_unit=""
	rm -rf "felix-$stack"
	sleep "$pause"
}

echo "# $(date -Is) $(uname -m) $(nproc) cores, $(java -version 2>&1 | head -1)"
echo "# other services of the device were running during the measurement, CPUWeight=$weight"
for round in $(seq "$rounds"); do
	echo "##### round $round, 512 MB, 2 processors, default options"
	run sjrws 512M 200% "$server_cpus" " "
	run jersey 512M 200% "$server_cpus" " "
	echo "##### round $round, 128 MB, 1 processor, small options"
	run sjrws 128M 100% "${server_cpus##*,}" "$small"
	run jersey 128M 100% "${server_cpus##*,}" "$small"
	echo "##### round $round, 96 MB, half a processor, small options"
	run sjrws 96M 50% "${server_cpus##*,}" "$small"
done
