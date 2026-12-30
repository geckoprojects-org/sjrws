#!/bin/bash
# A long run with little load: SJRWS with the servers of the JDK and of Netty, a few requests per second, open event
# streams and changing services. Memory, threads and open files must not grow, and there must be no errors.
# Usage: ./steady.sh prepare         fills target/steady, needs the jars of the workspace and ./matrix.sh once before
#        ./steady.sh run [seconds] [seconds between two reports]     default 3 days, every 5 minutes
# For a device, copy the content of target/steady; it needs nothing but a Java 25 runtime. There, for example:
#   systemd-run --user --unit=sjrws-steady -p MemoryMax=384M -p MemorySwapMax=0 -p CPUQuota=50% -p CPUWeight=20 "$PWD/steady.sh" run
# Everything stays in the folder, the servers listen on 127.0.0.1 only (ports 18091 and 18092). Results: steady.log
set -euo pipefail
cd "$(dirname "$0")"
if [ "${1:-}" = prepare ]; then
	work=target/steady
	rm -rf "$work" && mkdir -p "$work/classes"
	mvn -q -B -f app/pom.xml package
	cp target/matrix/classes/*.jar "$work/classes"
	javac -cp "$work/classes/*" -d "$work/classes" launcher/*.java
	for transport in jdk netty; do
		cp -r "target/matrix/sjrws-$transport" "$work/$transport"
		rm -f "$work/$transport"/org.gecko.sjrws.*
		for module in common client client.jdk server "server.$transport" whiteboard; do
			cp "../org.gecko.sjrws.$module/generated/org.gecko.sjrws.$module.jar" "$work/$transport"
		done
		cp app/target/perf.app-1.0.0.jar "$work/$transport/zz-app.jar"
	done
	cp steady.sh "$work"
	exit
fi
[ "${1:-}" = run ] || { sed -n '2,10s/^# \?//p' "$0"; exit 1; }
seconds=${2:-259200} interval=${3:-300}
options="-Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:+ExitOnOutOfMemoryError -XX:ReservedCodeCacheSize=24m -XX:MaxDirectMemorySize=16m"
export MALLOC_ARENA_MAX=2
servers=()
trap '[ ${#servers[@]} = 0 ] || kill "${servers[@]}" 2> /dev/null' EXIT
trap 'exit 130' INT TERM HUP
rm -rf release felix-jdk felix-netty
{
	echo "# $(date -Is) $(uname -m), $(java -version 2>&1 | head -1), $seconds s, $options"
	sha256sum jdk/org.gecko.sjrws.* netty/org.gecko.sjrws.server.netty.jar | sed 's/^/# /'
} > steady.log
port=18091
for transport in jdk netty; do
	java $options "-Dperf.storage=$PWD/felix-$transport" "-Dperf.release=$PWD/release" -cp "$PWD/classes:$PWD/classes/*" Launcher "$transport" \
		org.gecko.sjrws.whiteboard "sjrws.port=$port" > "server-$transport.log" 2>&1 &
	servers+=($!)
	for _ in $(seq 600); do curl -sf -m 5 "http://127.0.0.1:$port/perf/hello/x" > /dev/null && break; sleep 0.1; done
	port=$((port + 1))
done
java $options -cp "$PWD/classes" Steady "$seconds" "$interval" jdk=18091 netty=18092 >> steady.log 2>&1
touch release
wait "${servers[@]}" || true
servers=()
sed -n 's/^released: /jdk /p' server-jdk.log >> steady.log
sed -n 's/^released: /netty /p' server-netty.log >> steady.log
