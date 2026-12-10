# App Logger: research and design rationale

This document explains why App Logger exists, what else is out there, and how
OS and JDK constraints shaped the design in [`SPEC.md`](SPEC.md). Sources were
checked in December 2026. Numbers in brackets link to the
[References](#7-references).

## 1. Problem and use cases

The request is simple: *show me the last N lines of this application's log,
over HTTP, without a shell on the box.* It comes up in several places:

- **Locked-down Windows servers.** Operators can RDP in, but cannot install
  Node.js, Python or a log agent, and support staff have no access at all.
- **Legacy Java hosts** (Tomcat, JBoss/WildFly, batch jobs). A JRE is already
  installed. The logs are plain files with daily rotation, and nobody is going
  to change the app's logging configuration.
- **Support and QA teams** who need to read a stack trace without SSH or RDP.
- **Quick health dashboards.** One page shows the newest lines of five logs on
  one host.
- **Machines and agents.** Monitoring probes, scripts and AI agents can call a
  small JSON endpoint that returns bounded, recent text. That is easier than
  querying a log platform.

Today's options are awkward. `tail -f` needs a shell. A full log pipeline means
an agent, a backend and a UI, all to read 200 lines. Viewers built into a
framework work only for apps built on that framework. Most small web tailers
need a language runtime on the host and have no service integration.

## 2. Landscape

| Tool | Host runtime | Footprint | HTTP API / UI | OS service out of the box | Any app's files | Licence | Status (Dec 2026) |
|---|---|---|---|---|---|---|---|
| frontail [[1]](https://github.com/mthenw/frontail) | Node.js (npm), or a release binary | npm package | Web UI (streaming) | No | Yes | MIT [[2]](https://registry.npmjs.org/frontail) | Last npm release 4.9.2, Feb 2021 [[2]](https://registry.npmjs.org/frontail) |
| tailon [[3]](https://github.com/gvalkov/tailon) | None (Go binary) | Single binary | Web UI over tail/grep/awk/sed | No | Yes | Apache-2.0 | v2.0.0, Oct 2024 [[4]](https://releasealert.dev/github/gvalkov/tailon) |
| Logdy [[5]](https://github.com/logdyhq/logdy-core) | None (Go binary) | Single binary | Web UI, REST input, API key | Not documented | Yes (`follow`, stdin) | Apache-2.0 | v0.17.1; 0.17.0 dated June 2025 [[5]](https://github.com/logdyhq/logdy-core) [[6]](https://github.com/logdyhq/logdy-core/releases) |
| lnav [[7]](https://raw.githubusercontent.com/tstack/lnav/master/README.md) | None (static binary) | Single binary | **Terminal UI only** | n/a | Yes | BSD-2-Clause [[8]](https://github.com/tstack/lnav/blob/master/LICENSE) | Active: v0.14.1 stable, v0.15 betas [[9]](https://github.com/tstack/lnav/releases) |
| Dozzle [[10]](https://github.com/amir20/dozzle) | Docker | Container | Web UI | Runs as a container | **No**, container logs only | MIT | Active, v11.x [[11]](https://github.com/amir20/dozzle/releases) |
| Spring Boot Actuator `logfile` [[12]](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html) | The app itself | In-process | HTTP, byte `Range` [[13]](https://docs.spring.io/spring-boot/api/rest/actuator/logfile.html) | n/a | **No**, only that Spring app's file | Apache-2.0 [[61]](https://github.com/spring-projects/spring-boot) | Maintained |
| Commons IO `Tailer` [[14]](https://commons.apache.org/proper/commons-io/apidocs/org/apache/commons/io/input/Tailer.html) | JVM | Library | None | n/a | Library only | Apache-2.0 [[60]](https://commons.apache.org/proper/commons-io/) | Maintained (2.22.0, Apr 2026) [[60]](https://commons.apache.org/proper/commons-io/) |
| LogViewer (sevdokimov) [[22]](https://github.com/sevdokimov/log-viewer) | Java 8+ | Distribution with script | Rich web UI | Not documented | Yes | Apache-2.0 | v1.0.11 [[23]](https://github.com/sevdokimov/log-viewer/releases) (year not verified) |
| logstation [[24]](https://github.com/jdrews/logstation) | None (Go binary) | Single binary | Web UI | Not documented | Yes | Not stated on README | v3.1.4 [[25]](https://github.com/jdrews/logstation/releases) (year not verified) |
| Fluent Bit [[15]](https://github.com/fluent/fluent-bit) | None (C) | Agent | Forwards to outputs | Via its packages (not verified here) | Yes | Apache-2.0 | Active, v5.x |
| Vector [[17]](https://github.com/vectordotdev/vector) | None (Rust) | Agent | Forwards to sinks | Via its packages (not verified here) | Yes | MPL-2.0 | Maintained |
| Grafana Alloy [[19]](https://grafana.com/docs/alloy/latest/) | None (Go) | Agent | Pipeline debug UI [[20]](https://github.com/grafana/alloy) | Via its packages (not verified here) | Yes | Apache-2.0 | Active, v1.22; replaces Promtail (EOL 2 Mar 2026) [[21]](https://grafana.com/docs/loki/latest/send-data/promtail/) |

Notes on the closest matches:

- **logstation** comes closest to App Logger's shape. It is a single binary
  that tails a configured set of files and serves them on a web page, with a
  loopback default (`127.0.0.1:8884`) [[24]](https://github.com/jdrews/logstation).
  Its README covers neither a JSON API for machine clients nor OS service
  installation.
- **LogViewer** is the closest *pure-Java* tool. It is a capable browser log
  viewer (filters, merged views, format detection) that runs standalone on
  Java 8+ or embedded in a Spring Boot app [[22]](https://github.com/sevdokimov/log-viewer).
  It is built for interactive exploration, not for bounded snapshots or a
  stable JSON contract, and its README does not cover service installation.
- **Spring Boot Actuator** serves the whole log file, or a byte range of it.
  The endpoint exists only when `logging.file.name` or `logging.file.path` is
  set, and by default only `health` is exposed over HTTP [[12]](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html).
  It offers byte ranges rather than "last N lines", and only inside a Spring web app.
- **Commons IO `Tailer`** implements `tail -f` as a listener callback, starting
  at the beginning or end of a file [[14]](https://commons.apache.org/proper/commons-io/apidocs/org/apache/commons/io/input/Tailer.html).
  It provides no last-N-lines read, no HTTP and no process model.
- **Shippers** (Fluent Bit, Vector, Alloy) save per-file read positions and
  resume from them, using a SQLite DB, checkpoints or fingerprints
  [[16]](https://docs.fluentbit.io/manual/pipeline/inputs/tail) [[18]](https://vector.dev/docs/reference/configuration/sources/file/).
  They exist to move every line to a backend.

**Where the gap is.** No tool we found combines all four of these: (a) nothing
to install beyond a JVM, or a bundled one; (b) a documented JSON API and a
dashboard; (c) one command that registers an OS service on Windows, macOS
*and* Linux; (d) Windows paths and rotation handled as first-class concerns.
The Go single-binary tools are the strongest alternatives where installing a
binary is allowed, and teams that need search should use LogViewer or lnav.

**What App Logger is not.** It is not a log shipper: it does not deliver every
line and keeps no read positions. It is not a search engine: there is no index
and no query language beyond include/exclude regexes and a substring filter.
It is not storage: snapshots live in memory and are replaced on each scan.

## 3. Platform mechanisms

### Windows

A service process must call `StartServiceCtrlDispatcher` from its main thread
within **30 seconds** of starting. That call connects the process to the
Service Control Manager (SCM) and does not return until every service in the
process has stopped. A console program that makes the call gets
`ERROR_FAILED_SERVICE_CONTROLLER_CONNECT` [[26]](https://learn.microsoft.com/en-us/windows/win32/api/winsvc/nf-winsvc-startservicectrldispatcherw).
The SCM then runs `ServiceMain` on a new thread. `ServiceMain` must register a
control handler immediately. It then reports state through `SetServiceStatus`:
either `SERVICE_START_PENDING` with wait hints, or `SERVICE_RUNNING` with no
controls accepted until initialisation finishes. It reports `SERVICE_STOPPED`
at the end [[27]](https://learn.microsoft.com/en-us/windows/win32/services/service-servicemain-function).
A service that misses the SCM's deadline is logged as a time-out (events
7000/7011). The deadline can be raised with `ServicesPipeTimeout`
[[28]](https://learn.microsoft.com/en-us/troubleshoot/windows-server/system-management-components/service-not-start-events-7000-7011-time-out-error).

`java.exe` makes none of these calls, so registering
`java -jar app.jar` directly as a service fails at start. The usual fix is a
native wrapper:

| Wrapper | Mechanism | State (Dec 2026) |
|---|---|---|
| WinSW | `.exe` plus XML; needs .NET Framework 4.6.1+ or a .NET 7 native build [[29]](https://github.com/winsw/winsw) | Latest stable v2.12.0; 3.x still alpha [[30]](https://github.com/winsw/winsw/releases) |
| NSSM | Generic service wrapper `.exe` | 2.24 from 2014; pre-release build from 2017 [[31]](https://nssm.cc/download) |
| procrun (Commons Daemon) | `prunsrv.exe`; `jvm`, `java` or `exe` mode, with `StartClass`/`StopClass` [[32]](https://commons.apache.org/proper/commons-daemon/procrun.html) | 1.6.1, May 2026 [[32]](https://commons.apache.org/proper/commons-daemon/procrun.html) |

We avoid all three. Each one is a third-party native binary that we would have
to ship, keep updated and justify to security reviewers. That breaks the
zero-dependency rule. WinSW needs .NET Framework or its .NET-based native
build, and NSSM has had no release since 2017. The Foreign Function & Memory (FFM) API (§4) lets the JVM make
the Win32 calls itself.

**Task Scheduler fallback.** Task Scheduler needs nothing extra, but its
defaults do not suit a long-running server. A task stops 72 hours after it
starts unless `ExecutionTimeLimit` is `PT0S`
[[33]](https://learn.microsoft.com/en-us/windows/win32/taskschd/tasksettings-executiontimelimit).
Restart-on-failure (`RestartOnFailure` with `Interval` ≥ `PT1M` and `Count`)
[[34]](https://learn.microsoft.com/en-us/windows/win32/taskschd/tasksettings-restartinterval)
cannot be set through `schtasks /create` options. `/create /xml` accepts a full
definition, while `/tr` is limited to 262 characters
[[35]](https://learn.microsoft.com/en-us/windows-server/administration/windows-commands/schtasks-create).
So App Logger registers tasks from XML.

### macOS

launchd runs *daemons*, which are system-wide, live in `/Library/LaunchDaemons`
and must be owned by root, and *agents*, which are per-user, live in
`~/Library/LaunchAgents` and run only while that user is logged in. A job must
not daemonize or fork itself. It should let launchd handle stdio and its
working directory, and it should handle `SIGTERM`
[[36]](https://developer.apple.com/library/archive/documentation/MacOSX/Conceptual/BPSystemStartup/Chapters/CreatingLaunchdJobs.html).

`launchctl bootstrap`/`bootout` replace the legacy `load`/`unload`. Domains are
`system`, `gui/<uid>` (the login session) and `user/<uid>` (which exists even
when the user is not logged in). `kickstart -k` restarts a running job, and the
`print` output is explicitly not a stable interface
[[37]](https://keith.github.io/xcode-man-pages/launchctl.1.html).

Plist keys we use [[38]](https://keith.github.io/xcode-man-pages/launchd.plist.5.html):

- `Label` and `ProgramArguments` (an argument array, so no shell quoting).
- `RunAtLoad` and `KeepAlive=true`. By default launchd respawns a job at most
  once every 10 s (`ThrottleInterval`).
- `ProcessType=Background`, which applies resource limits meant to keep the job
  from disrupting the user.
- `StandardOutPath` and `StandardErrorPath`.

### Linux

systemd **system** units run at boot. **User** units run inside the user's
service manager, which normally lives only for the length of a login.
`loginctl enable-linger` starts that manager at boot and keeps it running
after logout [[41]](https://www.freedesktop.org/software/systemd/man/latest/loginctl.html).
`Restart=on-failure` restarts on a non-zero exit, an unclean signal or a
timeout, but not after `systemctl stop`. `RestartSec` defaults to 100 ms, so
setting 5 s matters. `Type=exec` is recommended for long-running services,
because then `systemctl start` reports a missing binary as a failure
[[39]](https://www.freedesktop.org/software/systemd/man/latest/systemd.service.html).

The hardening directives work as follows [[40]](https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html):

- `NoNewPrivileges=true` blocks privilege gain through `execve()`, for example
  via setuid binaries.
- `ProtectSystem=full` makes `/usr`, the boot directories and `/etc`
  read-only.
- File-system namespacing options such as `ProtectSystem` are documented as
  **unavailable in user units** unless `PrivateUsers=` is also used.

The JVM exits with status 143 on `SIGTERM`, so systemd marks a stopped Java
service as *failed*. The common fix is `SuccessExitStatus=143`
[[42]](https://support.zabbix.com/browse/ZBX-11041) [[43]](https://lists.freedesktop.org/archives/systemd-devel/2011-December/004069.html).

Hosts without systemd exist; Alpine, for example, uses OpenRC
[[44]](https://wiki.alpinelinux.org/wiki/OpenRC). For those, App Logger prints a
generic recipe and does not guess.

## 4. What the JDK gives us for free

- **HTTP server.** Module `jdk.httpserver` exports `com.sun.net.httpserver`. The
  API has existed since 1.6 [[46]](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/com/sun/net/httpserver/package-summary.html),
  and JEP 408 calls the package officially supported
  [[47]](https://openjdk.org/jeps/408). The docs describe it as a minimal server,
  not a high-performance one. It exposes tunables such as
  `jdk.httpserver.maxConnections` and `sun.net.httpserver.maxReqTime`
  [[45]](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/module-summary.html).
  That fits a loopback dashboard serving a handful of clients.
- **Custom runtimes.** `jlink` builds a runtime image with only the modules we
  need. JEP 493 (JDK 24) lets `jlink` work from the installed JDK without JMOD
  files. Vendors opt in at build time, and the feature does **not** support
  cross-OS/arch linking [[48]](https://openjdk.org/jeps/493). Temurin 24 enabled
  it and dropped the `jmods` folder [[49]](https://adoptium.net/blog/2025/03/eclipse-temurin-jdk24-jep493-enabled).
  JMODs came back as a separate download in 24.0.2
  [[50]](https://www.ej-technologies.com/blog/2025/08/with-temurin-24-0-2-adoptium-jdks-can-again-be-modularized-by-install4j/).
  This means each archive must be linked on its own OS and architecture, which
  is what our CI matrix does.
- **FFM API.** JEP 454 was a standard (non-preview) feature in JDK 22, GA on
  19 March 2024 [[51]](https://openjdk.org/projects/jdk/22/). Downcalls and
  upcall stubs are *restricted methods*. Using them without native access
  enabled prints a warning by default (JDK 24+); access is granted with
  `--enable-native-access=ALL-UNNAMED` or the executable JAR manifest attribute
  `Enable-Native-Access: ALL-UNNAMED`
  [[52]](https://www.oracle.com/java/technologies/javase/22-relnote-issues.html)
  [[53]](https://docs.oracle.com/en/java/javase/26/core/restricted-methods.html).
  With FFM, the dispatcher, `ServiceMain` (an upcall) and `SetServiceStatus`
  can all be written in Java, with no JNI and no C toolchain.
- **Multi-release JARs.** With JEP 238, a JDK 22+ runtime loads
  `META-INF/versions/22/…` classes, while older runtimes see only the root
  classes [[54]](https://openjdk.org/jeps/238). The FFM service host is therefore
  an overlay on a Java 17 baseline.
- **Release picture.** LTS releases are 17, 21 and 25. Java 26 (March 2026) and
  27 (September 2026) are non-LTS, and 29 (September 2027) is the next planned
  LTS [[55]](https://www.oracle.com/java/technologies/java-se-support-roadmap.html).
  Java 27 shipped on 15 September 2026
  [[56]](https://www.oracle.com/news/announcement/oracle-releases-java-27-and-strengthens-post-quantum-cryptography-support-2026-09-15/).
  Bundling 25 means bundling the current LTS. Oracle's Premier Support for 17
  ended in September 2026 (Extended runs to 2029), which is worth reviewing
  for the baseline in a later release.

## 5. Design decisions

| Decision | Alternatives | Why |
|---|---|---|
| INI-style config, own parser | `.properties`, YAML, JSON | `Properties` treats `\` as an escape and silently drops invalid escapes [[57]](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Properties.html). `C:\new\logs` becomes a newline, and `C:\Program Files` loses its backslash. YAML needs a library, and JSON needs `\\`. INI is small to parse and keeps backslashes literal. |
| Backward 64 KiB chunk reads, capped by `max-scan-bytes` | Read whole file; keep offsets like shippers | Cost depends on N, not on file size. Saving no state makes rotation and truncation trivial. |
| Interval snapshots | Streaming (SSE/WebSocket) | Snapshots are cacheable and stable for scripts and agents, and need no long-lived connections on a minimal HTTP server. `refresh=true` covers "now". |
| Loopback bind, token, `Host` check | Open bind; TLS; OS auth | The safe default is local-only. Checking `Host` defends against DNS rebinding when no token is set. Remote access needs an explicit token. |
| JDK-only build (`Build.java`) | Maven, Gradle | Nothing to download, and the build is reproducible on air-gapped hosts. |
| Bundled jlink runtime (25) | Require a system JRE | Hosts without Java work, and the release archive carries the current LTS. |
| Native service via FFM, Task Scheduler fallback | WinSW, NSSM, procrun | No third-party binaries. On JDK < 22, the Task Scheduler XML still gives no time limit and restart-on-failure. |

## 6. Risks and open questions

- **`com.sun.*` API.** It is supported and exported, but it is a JDK API, not
  Java SE. The SPI allows swapping the implementation if needed
  [[45]](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/module-summary.html).
- **Native access.** The manifest attribute applies only to `java -jar`, so the
  service command line must still pass `--enable-native-access`. The docs say
  `deny` will become the default in a future release
  [[53]](https://docs.oracle.com/en/java/javase/26/core/restricted-methods.html).
  An FFM bug can crash the JVM, which is why the native host is kept small and
  tested on Windows x64 and arm64.
- **Encodings.** Windows apps often write UTF-16 or legacy code pages
  [[16]](https://docs.fluentbit.io/manual/pipeline/inputs/tail). The UTF-16/32
  slow path and an explicit `charset` setting are needed, and a wrong setting
  silently produces replacement characters.
- **High line rates.** Lines that arrive and rotate away between two scans are
  never seen. That is acceptable for a viewer, but the docs should say so and
  point to shippers for completeness.
- **Exposing logs.** Logs carry secrets and PII; Spring's docs give the same
  warning for `logfile` [[12]](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html).
  Keep the defaults strict, never log tokens, and consider an optional
  redaction regex.
- **Unsigned binaries.** macOS Gatekeeper uses notarization tickets for
  Developer ID-signed software. Since macOS 10.15, Developer ID software must be
  notarized [[58]](https://developer.apple.com/documentation/security/notarizing-macos-software-before-distribution).
  We expect unsigned archives downloaded in a browser to need manual approval
  or quarantine removal; this has to be confirmed in testing. Windows SmartScreen warns on files and publishers without
  reputation [[59]](https://learn.microsoft.com/en-us/windows/security/operating-system-security/virus-and-threat-protection/microsoft-defender-smartscreen/).
  Signing is an open question for 1.0.
- **systemd user units and `ProtectSystem`.** See §3. The renderer should emit
  namespacing directives only for system scope, or this should be verified on
  current systemd.
- **launchd over SSH.** `gui/<uid>` requires a login session, while `user/<uid>`
  does not [[37]](https://keith.github.io/xcode-man-pages/launchctl.1.html).
  User-scope install on headless Macs needs testing.

## 7. References

1. mthenw/frontail, GitHub. <https://github.com/mthenw/frontail>
2. frontail package metadata, npm registry. <https://registry.npmjs.org/frontail>
3. gvalkov/tailon, GitHub. <https://github.com/gvalkov/tailon>
4. tailon release history, releasealert.dev. <https://releasealert.dev/github/gvalkov/tailon>
5. logdyhq/logdy-core, GitHub. <https://github.com/logdyhq/logdy-core>
6. logdy-core releases, GitHub. <https://github.com/logdyhq/logdy-core/releases>
7. lnav README. <https://raw.githubusercontent.com/tstack/lnav/master/README.md>
8. lnav LICENSE. <https://github.com/tstack/lnav/blob/master/LICENSE>
9. lnav releases, GitHub. <https://github.com/tstack/lnav/releases>
10. amir20/dozzle, GitHub. <https://github.com/amir20/dozzle>
11. Dozzle releases, GitHub. <https://github.com/amir20/dozzle/releases>
12. Spring Boot reference: Actuator endpoints. <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html>
13. Spring Boot Actuator API: Log File (`logfile`). <https://docs.spring.io/spring-boot/api/rest/actuator/logfile.html>
14. Apache Commons IO `Tailer` Javadoc. <https://commons.apache.org/proper/commons-io/apidocs/org/apache/commons/io/input/Tailer.html>
15. fluent/fluent-bit, GitHub. <https://github.com/fluent/fluent-bit>
16. Fluent Bit manual: Tail input. <https://docs.fluentbit.io/manual/pipeline/inputs/tail>
17. vectordotdev/vector, GitHub. <https://github.com/vectordotdev/vector>
18. Vector docs: File source. <https://vector.dev/docs/reference/configuration/sources/file/>
19. Grafana Alloy documentation. <https://grafana.com/docs/alloy/latest/>
20. grafana/alloy, GitHub. <https://github.com/grafana/alloy>
21. Grafana Loki docs: Promtail (end of life). <https://grafana.com/docs/loki/latest/send-data/promtail/>
22. sevdokimov/log-viewer, GitHub. <https://github.com/sevdokimov/log-viewer>
23. log-viewer releases, GitHub. <https://github.com/sevdokimov/log-viewer/releases>
24. jdrews/logstation, GitHub. <https://github.com/jdrews/logstation>
25. logstation releases, GitHub. <https://github.com/jdrews/logstation/releases>
26. Microsoft Learn: StartServiceCtrlDispatcherW. <https://learn.microsoft.com/en-us/windows/win32/api/winsvc/nf-winsvc-startservicectrldispatcherw>
27. Microsoft Learn: Service ServiceMain Function. <https://learn.microsoft.com/en-us/windows/win32/services/service-servicemain-function>
28. Microsoft Learn: A slow service does not start due to time-out error. <https://learn.microsoft.com/en-us/troubleshoot/windows-server/system-management-components/service-not-start-events-7000-7011-time-out-error>
29. winsw/winsw, GitHub. <https://github.com/winsw/winsw>
30. WinSW releases, GitHub. <https://github.com/winsw/winsw/releases>
31. NSSM download page. <https://nssm.cc/download>
32. Apache Commons Daemon: Procrun. <https://commons.apache.org/proper/commons-daemon/procrun.html>
33. Microsoft Learn: TaskSettings.ExecutionTimeLimit. <https://learn.microsoft.com/en-us/windows/win32/taskschd/tasksettings-executiontimelimit>
34. Microsoft Learn: TaskSettings.RestartInterval. <https://learn.microsoft.com/en-us/windows/win32/taskschd/tasksettings-restartinterval>
35. Microsoft Learn: schtasks create. <https://learn.microsoft.com/en-us/windows-server/administration/windows-commands/schtasks-create>
36. Apple Documentation Archive: Creating Launch Daemons and Agents. <https://developer.apple.com/library/archive/documentation/MacOSX/Conceptual/BPSystemStartup/Chapters/CreatingLaunchdJobs.html>
37. launchctl(1) man page. <https://keith.github.io/xcode-man-pages/launchctl.1.html>
38. launchd.plist(5) man page. <https://keith.github.io/xcode-man-pages/launchd.plist.5.html>
39. systemd.service(5). <https://www.freedesktop.org/software/systemd/man/latest/systemd.service.html>
40. systemd.exec(5). <https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html>
41. loginctl(1). <https://www.freedesktop.org/software/systemd/man/latest/loginctl.html>
42. Zabbix ZBX-11041: Java gateway exit status 143 under systemd. <https://support.zabbix.com/browse/ZBX-11041>
43. systemd-devel: "Cannot make java exit 0 on SIGTERM". <https://lists.freedesktop.org/archives/systemd-devel/2011-December/004069.html>
44. Alpine Linux wiki: OpenRC. <https://wiki.alpinelinux.org/wiki/OpenRC>
45. Java SE 25 API: module `jdk.httpserver`. <https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/module-summary.html>
46. Java SE 25 API: package `com.sun.net.httpserver`. <https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/com/sun/net/httpserver/package-summary.html>
47. JEP 408: Simple Web Server. <https://openjdk.org/jeps/408>
48. JEP 493: Linking Run-Time Images without JMODs. <https://openjdk.org/jeps/493>
49. Adoptium: Eclipse Temurin JDK 24 enables JEP 493. <https://adoptium.net/blog/2025/03/eclipse-temurin-jdk24-jep493-enabled>
50. ej-technologies: With Temurin 24.0.2, Adoptium JDKs can again be modularized. <https://www.ej-technologies.com/blog/2025/08/with-temurin-24-0-2-adoptium-jdks-can-again-be-modularized-by-install4j/>
51. OpenJDK: JDK 22 project page. <https://openjdk.org/projects/jdk/22/>
52. Oracle: JDK 22 release notes. <https://www.oracle.com/java/technologies/javase/22-relnote-issues.html>
53. Java SE 26 Core Libraries guide: Restricted Methods. <https://docs.oracle.com/en/java/javase/26/core/restricted-methods.html>
54. JEP 238: Multi-Release JAR Files. <https://openjdk.org/jeps/238>
55. Oracle Java SE Support Roadmap. <https://www.oracle.com/java/technologies/java-se-support-roadmap.html>
56. Oracle press release: Oracle Releases Java 27 (15 Sep 2026). <https://www.oracle.com/news/announcement/oracle-releases-java-27-and-strengthens-post-quantum-cryptography-support-2026-09-15/>
57. Java SE 25 API: `java.util.Properties`. <https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/Properties.html>
58. Apple Developer: Notarizing macOS software before distribution. <https://developer.apple.com/documentation/security/notarizing-macos-software-before-distribution>
59. Microsoft Learn: Microsoft Defender SmartScreen overview. <https://learn.microsoft.com/en-us/windows/security/operating-system-security/virus-and-threat-protection/microsoft-defender-smartscreen/>
60. Apache Commons IO home page. <https://commons.apache.org/proper/commons-io/>
61. spring-projects/spring-boot, GitHub. <https://github.com/spring-projects/spring-boot>
