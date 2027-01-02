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

## Under heavy load

Measured on the notebook in the night to January 1, 2027, with `performance/matrix.sh`: 512 MB of heap, four cores for the server, four for the load generator, three rounds of 8 seconds per case, median. "SJRWS Servlet" and "Jersey" run in the same Jetty 12 of Felix, Jersey with the servlet whiteboard of `org.eclipse.osgitech.rest` 1.2.3. SJRWS Netty was measured again in the morning with the changes which came out of the night. No request failed in any case. Responses per second:

| | SJRWS Servlet | Jersey | SJRWS JDK | SJRWS Jetty | SJRWS Netty |
|---|---:|---:|---:|---:|---:|
| Small response, 16 connections | 147,633 | 114,112 | 148,412 | 149,447 | 140,763 |
| Small response, 2000 | 112,444 | 116,880 | 116,888 | 128,822 | 120,048 |
| Request of 200 KB, 16 | 49,542 | 47,110 | 50,161 | 50,450 | 44,417 |
| Request of 200 KB, 2000 | 44,633 | 41,443 | 44,272 | 44,832 | 24,250 |
| Response of 1 MB, 200 | 5,712 | 6,261 | 4,747 | 6,256 | 4,626 |
| Response of 1 MB, 2000 | 6,268 | 6,067 | 5,863 | 5,944 | 3,490 |
| Stream of 100 events, 16 | 11,655 | 7,969 | 13,779 | 10,761 | 16,146 |
| Stream of 100 events, 2000 | 13,197 | 8,281 | 13,674 | 12,693 | 9,072 |

- **Against Jersey in the same container**, SJRWS answers small requests up to 29 % faster and event streams 38 to 59 % faster. With small responses and 2000 connections Jersey was 4 % ahead, which is within the spread.
- **`server.jdk` with large responses:** the web server of the JDK sends a response without a length in pieces of 4 KB, each with a system call of its own. With a known length, for example a `byte[]` or a file, this does not apply.
- **`server.netty`** is ahead with event streams on a few connections and behind with large bodies on very many.

**75 minutes of everything at the same time**, while resources came and went (14,080 changes per server):

| | SJRWS Servlet | Jersey | SJRWS JDK | SJRWS Jetty | SJRWS Netty |
|---|---:|---:|---:|---:|---:|
| Memory of the process at the end | 435 MB | 574 MB | 384 MB | 415 MB | 418 MB |
| Heap after a collection | 10.8 MB | 12.6 MB | 6.7 MB | 9.0 MB | 8.3 MB |
| Threads | 82 | 79 | 23 | 22 | 19 |
| A change takes effect after, median | 1 ms | 51 ms | 1 ms | 1 ms | 1 ms |

Heap, threads and open files did not grow on any of them. The long run of SJRWS Netty took place before the changes mentioned above.

**Injection** with the bundle `inject` costs about 1 to 3 µs of processor time per request with 16 connections.

The raw data is in `performance/results/notebook-load-2026-12-31/`.

## Three days on a Raspberry Pi 5

From December 30, 2026 to January 2, 2027 SJRWS JDK and SJRWS Netty ran for 68 hours on a Raspberry Pi 5, next to a smart home which was in use, with `performance/steady.sh`: 32 MB of heap and the other settings for small devices below. Each server received a good four requests per second, including 200 KB uploads and 1 MB responses, kept four event streams open and had services come and go every five minutes (3,278 changes per server):

| | SJRWS JDK | SJRWS Netty |
|---|---:|---:|
| Requests | 1,028,671 | 1,028,604 |
| Events | 981,184 | 981,192 |
| Memory of the process after 1 hour | 85 MB | 96 MB |
| Memory of the process after 24 hours | 86 MB | 97 MB |
| Memory of the process at the end, also the maximum | 87 MB | 97 MB |
| Heap after a collection, after 1 hour and at the end | 7.5 and 7.4 MB | 8.9 and 8.3 MB |
| Threads | 22 | 17 |
| Open files | 37 | 47 |
| Processor time, share of one core | 0.5 % | 0.5 % |
| A change takes effect after, median | 9 ms | 14 ms |
| Stopping all bundles at the end | 0.7 s | 0.7 s |

- **No growth:** heap, threads and open files stayed the same from the first hour to the last. After stopping all bundles only platform threads of the JDK and of the OSGi framework were left. Virtual threads were not counted in this run.
- **Seven event streams of SJRWS JDK broke off** on three occasions, no other call failed. Each time the stream had just begun with an extension which was removed a moment later. SJRWS then ends the stream on purpose, because it works with an object which is gone. Today the log names this cause. An `EventSource` in the browser connects again by itself. This is not a matter of the transport.
- The run used the state of December 30, before the last changes to `server.netty`.

The raw data is in `performance/results/raspberry-pi-5-steady-2026-12-30/`.

## The client under load

Measured on the notebook in the night to January 2, 2027, with `MODE=client performance/matrix.sh`: 512 MB of heap, four cores for the client, four for the server (always SJRWS Netty), three rounds of 4 seconds per case, median. All callers share one client and call again as soon as they have read the response. "Jersey" is the Jersey client 3.1.3 with its default connector. With one caller the table shows the processor time per call from a platform thread, with 16 and 200 callers the calls per second from virtual threads:

| | `jdk` | `apache` | `jetty` | `netty` | Jersey |
|---|---:|---:|---:|---:|---:|
| Small response, 1 caller | 786 µs | 104 µs | 552 µs | 237 µs | 123 µs |
| Small response, 16 callers | 13,405/s | 49,325/s | 22,000/s | 60,888/s | 21,071/s |
| Small response, 200 callers | 17,325/s | 40,100/s | 18,456/s | 63,788/s | 22,049/s |
| Request of 200 KB, 1 caller | 631 µs | 139 µs | 555 µs | 293 µs | 132 µs |
| Request of 200 KB, 16 callers | 10,575/s | 20,554/s | 16,217/s | 19,333/s | 16,789/s |
| Request of 200 KB, 200 callers | 2,935/s | 11,703/s | 10,936/s | 10,753/s | 14,470/s |
| Response of 1 MB, 1 caller | 2,139 µs | 309 µs | 952 µs | 876 µs | 321 µs |
| Response of 1 MB, 16 callers | 2,467/s | 5,870/s | 5,720/s | 3,158/s | 5,798/s |
| Response of 1 MB, 200 callers | 1,436/s | 4,781/s | 4,545/s | 2,337/s | 4,797/s |
| `SseEventSource`, 100 events, 1 caller | 1,538 µs | 763 µs | 717 µs | 466 µs | 1,091 µs |
| `SseEventSource`, 100 events, 16 callers | 5,331/s | 12,281/s | 9,488/s | 10,818/s | 2,805/s |
| `SseEventSource`, 100 events, 200 callers | 6,805/s | 10,195/s | 7,872/s | 9,602/s | 3,285/s |

- **`apache`** needs the least processor time of our transports for single calls with and without large bodies, and is about as fast as Jersey or faster, except for large requests with 200 callers.
- **`netty`** is the fastest with many small calls. One thread does all of its network work, so it falls behind with large responses to many callers.
- **`jdk`** is the slowest in nearly all cases. The work goes into the HTTP client of the JDK itself, see [Transports](./configuration#transports). It remains the default because it needs no further library. An application which calls often or with large bodies should use `apache`.
- **Event streams:** the event source of SJRWS gets by with a virtual thread. With 200 virtual callers the process had at most 15 operating system threads, with Jersey 112 to 177.

This measurement found two faults, both are fixed: `netty` read large responses at about a quarter of the speed (fixed before the night), and with `apache` closing an event source could fail with "Inconsistent codec state" while an event was arriving (7 times in the whole night, no other call failed).

The raw data is in `performance/results/notebook-client-2027-01-01/`.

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
