# Resource consumption

## Comparison with the Jersey-based whiteboard

Both whiteboards run with the same application (20 resources) on Java 25. SJRWS uses the transport `server.jdk`, the counterpart is `org.eclipse.osgitech.rest.jetty` 1.2.3 with Jersey 3.1.3 and Jetty 11. Measured on December 26, 2026 in two environments, three times each; the median is given:

- **Notebook:** x86-64, 16 cores, in a container with `performance/run.sh`. The limits are set by podman.
- **Raspberry Pi 5:** 8 GB, Ubuntu 26.04, without a container with `performance/device.sh`. The limits are set by systemd, and the server runs on two fixed cores. Other services were running on the device alongside.

The load generator ran on the same machine in each case. The raw data of both measurements is in `performance/results/`.

In short: in both environments SJRWS needs considerably fewer threads, classes and memory and starts faster. The Raspberry Pi needs around 40 to 50 MB more memory than the notebook for the same thing. How large the gap in throughput is depends strongly on the environment, see below.

**512 MB, 2 processors, default values of the JVM**

| | Notebook SJRWS | Notebook Jersey | Pi 5 SJRWS | Pi 5 Jersey |
|---|---:|---:|---:|---:|
| Bundles, with SCR and ConfigurationAdmin | 13 | 42 | 13 | 42 |
| Size of the bundles | 1.4 MB | 10 MB | 1.4 MB | 10 MB |
| Loaded classes | 3589 | 5118 | 3579 | 5126 |
| Uptime of the JVM at the first response | 0.7 s | 1.1 s | 1.6 s | 3.0 s |
| Memory after startup | 81 MB | 108 MB | 130 MB | 163 MB |
| Memory after the load | 131 MB | 217 MB | 178 MB | 262 MB |
| Peak under load, counted by the system | not measured | not measured | 158 MB | 256 MB |
| Heap after the load | 7 MB | 13 MB | 7 MB | 13 MB |
| Threads after the load | 21 | 217 | 21 | 217 |
| Requests per second, 32 connections | 69,200 | 5,600 | 3,900 | 1,200 |
| Requests per second, 200 connections | 63,000 | 13,300 | 8,300 | 1,100 |
| 99 % of the responses with 200 connections | 18.5 ms | 66.9 ms | 87 ms | 1,117 ms |

**128 MB, 1 processor, settings as below**

| | Notebook SJRWS | Notebook Jersey | Pi 5 SJRWS | Pi 5 Jersey |
|---|---:|---:|---:|---:|
| Memory after startup | 72 MB | 91 MB | 118 MB | 146 MB |
| Peak under load, counted by the system | not measured | not measured | 112 MB | above the limit |
| Requests per second, 32 connections | 22,200 | 4,500 | 4,200 | terminated |
| Requests per second, 200 connections | 20,400 | terminated | 4,000 | terminated |

"Terminated" means: the server ran into the memory limit under load, on the Pi in all three rounds. "Memory" is the value that the process itself reports (RSS). It also contains shared files such as the libraries of the JDK and can therefore be above what the system counts against the limit.

**96 MB, half a processor, settings as below, SJRWS only**

| | Notebook | Pi 5 |
|---|---:|---:|
| Result | runs through without errors (one run) | terminated under load in all three rounds |
| Peak under load, counted by the system | 95 MB (the limit corresponds to 101 MB) | above the limit |
| Requests per second, 32 connections | 6,200 | |

**On the Raspberry Pi 5, 128 MB is the smallest measured limit, and the reserve is small.** Why the Pi needs more memory than the notebook has not been investigated yet.

### How to read the numbers

- **The gap in throughput depends on the environment.** In a container with 512 MB and 2 processors the JVM chooses the serial garbage collector and 128 MB of heap on its own. Jersey becomes very slow there, SJRWS does not. On the notebook without a container, with the same processor limit, Jersey reached around 42,000 requests per second in a single run and around 69,000 with two fixed cores assigned, SJRWS 80,000 and 100,000. So the factor of 12 from the table only applies to the small container.
- **Spread:** On the notebook the three runs of SJRWS differed from each other by at most 15 %, Jersey varied with 512 MB between 5,300 and 7,700 requests per second with 32 connections and between 12,900 and 22,200 with 200. On the Pi the runs of SJRWS were at 2,900 to 4,200 and at 7,500 to 11,500.
- **Load generator:** It ran on the same machine. On the Pi it may have limited the values of SJRWS.
- The numbers apply to small responses and only for comparison with each other.

## Settings for small devices

```sh
java -Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:+ExitOnOutOfMemoryError …
```

`ExitOnOutOfMemoryError` is important: otherwise a JVM without heap no longer responds, but does not exit either. This way it can be restarted.

If you expect less load, you save even more with smaller limits:

```properties
sjrws.max.requests=16
sjrws.max.connections=32
sjrws.max.entity.size=65536
```

## What the transports need

Without OSGi, 128 MB, 1 processor, settings as above:

| | JDK | Jetty | Netty |
|---|---:|---:|---:|
| Memory after startup | 55 MB | 61 MB | 62 MB |
| Peak under load, counted by the container | 71 MB | 47 MB | 73 MB |
| Requests per second, 32 connections | 13,900 | 20,600 | 13,300 |
| Requests per second, 200 connections | 10,000 | 11,900 | 8,100 |

These three ran at the same time. The differences are small; what matters more is what is already present.

## Why this is so

- Every request runs in a virtual thread, in a servlet container in the thread of the container. Waiting requests cost only a few kilobytes and no operating system thread. For the waiting time of all requests of a server there is a single timer.
- Bodies are passed through, not buffered, where the specification allows it.
- Reflection takes place once at registration, not on every request.
- Changes in the whiteboard are collected. 200 resources at startup lead to exactly one change to the `JakartarsServiceRuntime`.
