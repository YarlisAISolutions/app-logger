# Architecture

How App Logger is built, for contributors and the curious. The behaviour contract is
[SPEC.md](SPEC.md); the reasoning behind the design is [RESEARCH.md](RESEARCH.md).

## Contents

- [Principles](#principles)
- [Module map](#module-map)
- [Lifecycle](#lifecycle)
- [Threading model](#threading-model)
- [Path resolution and globs](#path-resolution-and-globs)
- [The tail algorithm](#the-tail-algorithm)
- [Snapshots](#snapshots)
- [HTTP server and router](#http-server-and-router)
- [Dashboard](#dashboard)
- [Service layer](#service-layer)
- [Multi-release JAR and the FFM host](#multi-release-jar-and-the-ffm-host)
- [Build and CI](#build-and-ci)

## Principles

| Principle | Consequence in the code |
|---|---|
| No dependencies | Only `java.base`, `jdk.httpserver` and `jdk.charsets`. Own INI parser, JSON writer, glob matcher, logger and test kit. The build is a single Java file. |
| Java 17 baseline | Main sources compile with `--release 17`. Java 22+ code lives in a separate overlay with a Java 17 fallback. |
| Every OS | No hard-coded separators or line endings. Paths with spaces and backslashes are tested on every OS. |
| Secure by default | Loopback bind, token for anything else, clients never choose file paths, log content is untrusted text. |
| Bounded | Never read a whole file; every read is capped by `lines`, `max-scan-bytes` and `max-line-length`. |
| Testable | Pure functions for parsing, rendering and path logic; all OS commands go through an interface with a fake for tests. |

## Module map

```mermaid
flowchart TB
    cli["cli: Main, commands, SetupWizard"] --> config["config: ConfigParser, Values, ConfigLocator"]
    cli --> app["App: lifecycle"]
    cli --> service["service: ServiceCli, managers, renderers"]
    app --> config
    app --> scan["scan: Scanner, SourceSnapshot"]
    app --> http["http: WebServer, Auth, SourceViews"]
    scan --> tail["tail: PathResolver, Glob, TailReader"]
    http --> scan
    service --> native["service.windows: NativeServiceHost"]
    native --> app
    util["util: Log, Json, Platform"]
```

`util` is used by every package and drawn unconnected to keep the diagram readable.

| Package `com.yarlis.applogger.…` | Main types | Role |
|---|---|---|
| (root) | `App`, `Version` | Start and stop the scanner and the HTTP server. |
| `cli` | `Main`, `Args`, `RunCommand`, `CheckCommand`, `TailCommand`, `InitCommand`, `SetupWizard`, `Help`, `ExampleConfig` | Command-line parsing and commands. `Main.execute(…)` never calls `System.exit`, so tests can call it. |
| `config` | `ConfigParser`, `Config`, `ServerConfig`, `Defaults`, `LogConfig`, `SourceConfig`, `Values`, `Match`, `ConfigLocator`, `AdHocConfig`, `ConfigException` | Parse and validate `applogger.conf` into immutable records; build a config from `run --file` options; find the file. |
| `tail` | `PathResolver`, `Glob`, `TailReader`, `TailOptions`, `TailResult`, `RegexTimeoutException` | Turn a path or glob into files; read the last lines of one file. |
| `scan` | `Scanner`, `SourceSnapshot`, `FileSnapshot`, `Status` | Schedule scans and publish immutable snapshots. |
| `http` | `WebServer`, `Auth`, `SourceViews`, `Response`, `HttpError`, `ContentTypes` | Router, security checks, JSON and text views, static assets. |
| `service` | `ServiceCli`, `ServiceManagers`, `SystemdServiceManager`, `LaunchdServiceManager`, `WindowsNativeServiceManager`, `WindowsTaskServiceManager`, `SystemdUnit`, `LaunchdPlist`, `WindowsTaskXml`, `WindowsServiceScript`, `NohupRecipe`, `CommandRunner`, `ServiceContext`, `ServiceSpec`, `PosixTrust`, `WindowsTrust`, `FileFacts`, `Programs` | Background-service install and control, trust checks. |
| `service.windows` | `NativeServiceHost`, `ServiceBody` | Host App Logger inside the Windows Service Control Manager. |
| `util` | `Log`, `Json`, `Platform`, `ControlChars`, `PrivateFiles` | Logging to stderr and a rotating file, JSON output, OS/arch/directories detection, control-character replacement for text output, owner-only config writing. |

Dashboard assets (`index.html`, `app.css`, `app.js`, SVGs) live in
`src/main/resources/com/yarlis/applogger/web/` and are served from the classpath.

## Lifecycle

```mermaid
sequenceDiagram
    participant User
    participant Main as cli.Main
    participant Run as RunCommand
    participant App
    participant Web as WebServer
    participant Scan as Scanner
    User->>Main: applogger run --config FILE
    Main->>Run: run(args)
    Run->>Run: ConfigLocator.find, ConfigParser.load
    Run->>App: App.start(config)
    App->>App: Log.configure([log] section)
    App->>Web: start() - bind guard, bind port
    App->>Scan: start() - schedule every source
    App-->>Run: app (listening)
    Run->>Run: add shutdown hook, awaitTermination()
    User->>Run: Ctrl+C / SIGTERM
    Run->>App: close() from the shutdown hook
    App->>Web: close()
    App->>Scan: close()
    App-->>Run: terminated
```

1. `Main.execute` dispatches the command. With no arguments it runs when a config file
   is found, starts `setup` in a terminal, and otherwise prints help and returns 2.
2. `RunCommand` loads the config (or builds one with `AdHocConfig`) and calls `App.start`.
3. `App.start` applies the `[log]` section, constructs the `Scanner` and `WebServer`,
   starts the HTTP server first (so a port conflict fails fast), logs
   `App Logger <version> listening on http://<host>:<port>`, then starts the scanner.
4. `RunCommand` installs a shutdown hook that calls `App.close()` and blocks in
   `awaitTermination()`.
5. `App.close()` is idempotent: it stops the HTTP server, then the scanner (waiting up
   to 1.5 s for running scans), then releases `awaitTermination()`.

The Windows service host uses the same `App.start(Path)` and `close()` from
`ServiceMain` instead of `RunCommand`.

## Threading model

| Thread(s) | Count | Daemon | Does |
|---|---|---|---|
| `main` | 1 | no | Runs the command; for `run`, waits in `awaitTermination()`. |
| `applogger-scan-N` | `min(4, number of sources)` | yes | `ScheduledExecutorService`; each source is scheduled with `scheduleWithFixedDelay(scan, 0, interval)`. These threads act as watchdogs: they start the scan and wait for it at most 30 s. |
| `applogger-scan-worker-N` | one per running scan | yes | Runs the scan body (resolve, open, read, filter). A fresh thread per scan, so a scan stuck in the kernel can be abandoned. |
| JDK HTTP dispatcher | 1 | yes | Accepts connections (`com.sun.net.httpserver`). |
| `applogger-http-N` | up to 32 | yes | Handle requests. Pool of 32, unbounded queue, backlog 64; idle threads time out. |
| `applogger-shutdown` | 1 | no | Shutdown hook: `App.close()`. |

Concurrency rules:

- Each source has a `ReentrantLock`. A scheduled scan and a forced refresh of the same
  source never run at the same time.
- The latest snapshot is held in an `AtomicReference<SourceSnapshot>`. HTTP threads
  only read it; they never touch files, except for `refresh=true`, which runs one scan
  under the source's lock. When a scan of that source is already running, a refresh
  waits up to 3 seconds for that scan's result (`tryLock` with a timeout) instead of
  starting another one. At most 4 callers may wait per source; the rest get the current
  snapshot at once, so a blocked source can never park the HTTP workers behind it.
- Forced refreshes are limited to one per source per second, measured from the end of
  the previous forced scan; inside that second the current snapshot is returned.
- **Watchdog.** The scheduler thread starts a new `applogger-scan-worker-N` daemon
  thread for the scan and waits up to 30 s. On timeout it interrupts the worker, leaves
  it behind and publishes `error: scan timed out after 30 s (blocked reading <path>)`.
  While that worker is alive, no second worker is started for the source; each scan
  reports `previous scan is still blocked (reading <path>)` instead. A source therefore
  holds at most one stuck thread (for example a read from a hung network share or a
  FIFO swapped in for the log file).
- A scan catches every `Throwable`. Nothing cancels the schedule, and a failure always
  becomes an `error` snapshot; stale lines are never left marked `ok`.
- State changes (`ok` → `missing`, `ok` → `error`, back to `ok`) are logged once per
  change, not on every interval.

## Path resolution and globs

`PathResolver.resolve(path, baseDir, all, maxFiles)` runs at the start of every scan.

- **Literal path** (no `* ? [ {`): resolved against the config directory. A regular file
  gives one result; a missing path gives none (`missing`); a symbolic link is an error
  unless `follow-symlinks = true`; anything else (a directory) is an error.
- **Glob**: `Glob.compile` normalises `\` to `/`, splits the pattern at the last
  separator before the first glob character into a base directory and a relative
  pattern, and compiles the relative pattern to a regex (`*` → `[^/]*`, `**/` →
  `(?:[^/]*/)*`, `?` → `[^/]`, classes and `{a,b}` alternatives). The base directory is
  resolved to its real path first (it may be a link), then walked with
  `Files.walkFileTree` without `FOLLOW_LINKS`, so linked sub-directories are never
  entered and linked files are skipped unless `follow-symlinks = true`; to a depth of 8 (less when the pattern
  has no `**` or `{`), stopping after 100,000 entries. Each regular file's path relative
  to the base, `/`-separated, is matched against the regex; case-insensitively on
  Windows.
- Matches are sorted by modification time, newest first (ties: greatest path first),
  and cut to 1 (`newest`) or `max-files` (`all`). A match whose modification time
  cannot be read ranks oldest instead of failing the whole source.

Because resolution happens on every scan and nothing is remembered, rotation and
newly created files need no special handling.

## The tail algorithm

`TailReader.tail(path, options)` returns the last `lines` lines of one file, oldest
first, plus a `truncated` flag and the file size.

### Opening

The file is opened with `FileChannel.open(path, READ)` — plus `NOFOLLOW_LINKS` unless
`follow-symlinks = true` — never `RandomAccessFile` or `FileInputStream`. After opening,
the path's attributes are read again (without following links): if it is no longer a
regular file, for example because a link was swapped in between resolution and open,
the read is refused. On Windows, NIO opens files with read, write and delete sharing, so
the application being tailed can keep writing, rename or delete the file. The size is
captured once; the reader never reads past it. If the file shrinks during the read (a
read returns end-of-file early), the attempt restarts with the new size, up to three
times, after which the scan reports an error.

### Fast path (byte-compatible charsets)

Used when `\n` and `\r` encode to the single bytes `0x0A` and `0x0D` and never occur
inside another character: UTF-8, ISO-8859-x, windows-125x, US-ASCII, Shift_JIS, GBK and
similar. The check is done once per charset by encoding `"\n\rA"`.

1. If the last byte is `\n`, the line end starts one byte earlier: a trailing
   terminator does not create an empty last line.
2. Read chunks of 64 KiB backwards from the end, never below
   `size - max-scan-bytes`.
3. Scan each chunk from its end towards its start. Every `\n` closes a line
   `[newline + 1, lineEnd)`; that line is emitted and `lineEnd` moves to the newline.
4. **Emit** a line: drop a trailing `\r`, drop a UTF-8 byte-order mark at offset 0,
   decode only the first `(max-line-length + 2) × 4 + 16` bytes (enough for any
   charset to produce more than `max-line-length` characters), cut to
   `max-line-length` characters with a trailing `…`, then apply `include`/`exclude`.
   Only lines that pass are counted. A line spanning chunks is read again with one
   positional read of that bounded size, so a gigantic single line cannot exhaust memory.
5. Stop as soon as `lines` lines have passed the filters.
6. If the start of the file was reached, the first line of the file is emitted too.
   If the scan limit was reached first, the oldest partial line is discarded (unless
   the byte before it is a newline) and the result is `truncated` when fewer than
   `lines` lines were found.
7. Reverse the collected lines, so the result is oldest first.

Decoding uses `CodingErrorAction.REPLACE`: malformed input becomes U+FFFD, never an
exception. Each line is decoded separately, so a multi-byte character is never split
across a chunk boundary.

### Worked example

File (9 bytes, `⏎` is `\n`), `lines = 2`, a 4-byte chunk to keep it small (the real
chunk is 64 KiB):

```text
offset  0  1  2  3  4  5  6  7  8
byte    a  ⏎  b  b  ⏎  c  c  c  ⏎
```

| Step | Action | State |
|---|---|---|
| 1 | Last byte (8) is `\n`, so `lineEnd = 8`. | lines: — |
| 2 | Read chunk `[4, 8)` = `⏎ c c c`. Scan from offset 7 down: offset 4 is `\n`. | emit `[5, 8)` = `ccc`; `lineEnd = 4`; lines: `ccc` |
| 3 | Read chunk `[0, 4)` = `a ⏎ b b`. Offset 1 is `\n`. | emit `[2, 4)` = `bb`; lines: `ccc`, `bb` → 2 lines, stop |
| 4 | Reverse. | result: `bb`, `ccc` |

Eight of the nine bytes were read; the line `a` was never decoded. On a 2 GB file the
work is the same: proportional to the lines requested, not to the file.

With `include = c` the same file would emit `ccc`, reject `bb`, continue to `a`
(rejected), reach the start of the file, and return just `ccc`.

### Slow path (UTF-16 and UTF-32)

In these encodings `\n` is two or four bytes and the byte `0x0A` can appear inside other
characters, so splitting on bytes is wrong. The reader:

1. For `UTF-16`/`UTF-32` without an explicit byte order, reads the byte-order mark at
   offset 0 (`FF FE` = little-endian, otherwise big-endian).
2. Reads a window at the end of the file, starting at 256 KiB, with the start aligned
   up to the code-unit size.
3. Decodes the window, removes a leading U+FEFF at offset 0, and walks backwards from
   the end over `\n`, applying `\r` removal, the length cut (copying at most
   `max-line-length + 2` characters of a line) and the filters, until `lines` lines are
   collected. The oldest piece is ignored when the window did not start at offset 0
   (it is partial).
4. If too few lines were found and the window did not reach the start of the file or
   its limit, the window grows four-fold and step 2 repeats. The limit is
   `min(size, max-scan-bytes, 64 MB)`. The usual "last 200 lines" therefore costs a few
   hundred kilobytes, not `max-scan-bytes`. A file holding only a byte-order mark has no
   lines.

### Regex deadline

`include`/`exclude` run on untrusted text, and some patterns backtrack for minutes on
one long line. A per-file `Filter` holds a time budget of 2 s for all matching in that
file during one scan. Each line is wrapped in a `DeadlineText`, a `CharSequence` whose
`charAt` checks the clock every 256 calls and throws `RegexTimeoutException` once the
deadline has passed; the regex engine reads characters only through `charAt`, so the
match stops there. A `StackOverflowError` from deeply recursive patterns is treated the
same. The scan then fails with `include/exclude took too long on a line; simplify the
pattern (avoid several .* and nested repetition)`.

## Snapshots

```text
SourceSnapshot(name, label, path, status, error, scannedAt, nextScanAt,
               scanDurationMs, intervalMs, linesRequested, files[])
FileSnapshot(file, size, modifiedAt, truncated, error, lines[])
```

Both are Java records with defensive `List.copyOf` copies: once published they never
change. A scan builds a complete new snapshot and swaps the `AtomicReference`, so a
reader sees either the old or the new snapshot, never a mix. Request-time views (`q`,
`lines`) create new filtered copies with `withFiles(…)`; the stored snapshot is untouched.

Status rules for one scan:

| Situation | Status |
|---|---|
| Not scanned yet | `pending` |
| No file matched, or every matched file vanished before it could be read | `missing` |
| Every file failed to read, or resolution itself failed | `error` (message in `error`) |
| At least one file read | `ok` (failed files carry their own `error`) |

## HTTP server and router

`WebServer` uses the JDK's `com.sun.net.httpserver.HttpServer` with one root context
and its own router. For every request, in this order:

1. The request body is never read (every route is `GET` or `HEAD`).
2. **Path check**: the raw path must start with `/` and must not contain `..`, `\`,
   `%2e`, `%2f`, `%5c`, `%00` or NUL (case-insensitive) → otherwise `400 Invalid path`.
3. **Host check** (only when bound to loopback without a token): `Host` must be
   `localhost`, `127.0.0.1`, `[::1]` or the configured `[server] host` value, with an
   optional port → otherwise `403`. The comparison is textual; nothing is resolved.
4. **Proxy guard** (only without a token): a `Forwarded`, `X-Forwarded-For`,
   `X-Forwarded-Host` or `X-Real-IP` header → `403` ("anonymous access is only for
   direct local clients; …").
5. **CORS preflight**: with `cors-origin` set, `OPTIONS` gets `204` with the allowed
   methods and headers.
6. **Method**: anything but `GET`/`HEAD` → `405` with `Allow`.
7. **Route**: `/`, `/index.html` and `/assets/<name>` (dashboard; `404` if disabled; the
   asset name must match `[A-Za-z0-9._-]+`), `/favicon.ico` (`302`), `/api/v1/health`,
   then the protected routes.
8. **Auth** (protected routes): `Authorization: Bearer` or `X-AppLogger-Token`, compared
   with `MessageDigest.isEqual` → otherwise `401` with `WWW-Authenticate`.
9. **Source name**: must match the source-name pattern and exist in the config →
   otherwise `404`. It is a map key, never a path.
10. **Parameters**: parsed strictly (`lines`, `q` up to 200 code points, `refresh`,
    `format`; duplicates and bad values are `400`).
11. **Response**: JSON via `util.Json`, or text via `SourceViews.text`, which replaces
    control characters (except TAB) with U+FFFD via `util.ControlChars`. Every response
    App Logger generates gets
    `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`,
    `Referrer-Policy: no-referrer`, and the CORS headers when configured; HTML gets the
    CSP header.

Any unexpected exception becomes `500 internal_error` and is logged; it never reaches
the client as a stack trace.

**JDK server tuning.** Before the first `HttpServer.create`, `WebServer.tuneJdkServer()`
sets JVM-wide JDK properties that the server reads once, unless the operator already
set them on the command line:

| Property | Value | Effect |
|---|---|---|
| `sun.net.httpserver.maxReqTime` | `10` | The complete request must arrive within 10 s, else the connection is closed. |
| `sun.net.httpserver.maxRspTime` | `60` | The client must read the response within 60 s. |
| `sun.net.httpserver.idleInterval` | `10` | Idle keep-alive connections are closed after 10 s. |
| `jdk.httpserver.maxConnections` | `512` | Upper bound on open connections. |

The JDK reads each request on a worker thread, so a client that sends slowly holds a
worker; 32 workers plus these timers keep a few slow connections from freezing the
server. There is still no per-client limit: many slow connections can crowd out others
for up to the timeout. Requests the JDK itself rejects (a malformed request line) get
its own plain error page, which bypasses the router and its headers.

The **bind guard** runs before binding: a non-loopback address without a token and
without `allow-anonymous = true` throws, and `run` exits with code 2.

`util.Json` escapes every control character below U+0020 as `\u00XX` and replaces
unpaired surrogates with U+FFFD, so any byte sequence from a log file produces valid
JSON.

## Dashboard

The dashboard is static: `index.html`, `app.css`, `app.js` and two SVGs, written in
plain ES2020 with no framework. The CSP (`default-src 'self'`) forbids inline scripts
and styles, so everything is in `/assets/`. All server data is written with
`textContent` or text nodes; `innerHTML` is never used.

It polls `/api/v1/sources` and the selected source on the chosen interval (default
5 s), pauses while the tab is hidden, and keeps retrying when the server is down.
Preferences (theme, lines, refresh, wrap, selected source) are kept in `localStorage`;
the token only in `sessionStorage`. A malformed URL hash (for example `#%`) is ignored rather than breaking the page.

## Service layer

```mermaid
flowchart LR
    cli["ServiceCli"] --> select["ServiceManagers.select(os, scope, mode)"]
    select --> sd["SystemdServiceManager"]
    select --> ld["LaunchdServiceManager"]
    select --> wn["WindowsNativeServiceManager"]
    select --> wt["WindowsTaskServiceManager"]
    sd --> r1["SystemdUnit.render"]
    ld --> r2["LaunchdPlist.render"]
    wn --> r3["WindowsServiceScript.render"]
    wt --> r4["WindowsTaskXml.render"]
    sd --> run["CommandRunner"]
    ld --> run
    wn --> run
    wt --> run
```

The design separates *what* from *how*:

- **`ServiceSpec`** describes the service: name, scope, Java executables, JVM
  arguments, JAR, absolute config path, log file, working directory, description.
- **Pure renderers** turn a spec into text: `SystemdUnit`, `LaunchdPlist`,
  `WindowsTaskXml`, `WindowsServiceScript`, `NohupRecipe`. They have no side effects,
  so their output is checked by golden tests on every OS, including quoting of paths
  with spaces, `%`, `$`, quotes and non-ASCII characters.
- **Managers** do the OS work: write files, run `systemctl`, `launchctl`, `schtasks`,
  `powershell.exe`. Every external command goes through the **`CommandRunner`**
  interface (a `ProcessBuilder` implementation with timeouts and captured output in
  production, a `FakeCommandRunner` in tests). `ServiceContext` carries the machine
  facts (OS, uid, root/elevation, paths) and can run in dry-run mode, where it prints
  the files and commands instead of executing them.
- **`ServiceCli`** parses options, builds the spec, picks the manager, and prints
  results and next steps. Errors carry an exit code and a concrete next command.

Windows PowerShell scripts are passed with `-EncodedCommand` (Base64 of UTF-16LE), so
no Win32 command-line quoting is involved. Task definitions are written as UTF-16LE XML
with a byte-order mark, to a temporary file with a random name. `Programs` resolves
helper programs to absolute paths (`%SystemRoot%\System32\sc.exe`, `schtasks.exe`,
`whoami.exe`, Windows PowerShell; `/usr/bin/systemctl`, `/bin/launchctl`, `id`), so a
same-named program in the working directory or early on the `PATH` is never run.

System scope adds two checks in `ServiceCli` before a manager is chosen:

- **`PosixTrust`** (Linux, macOS): resolves the real paths of the Java executable, the
  JAR and the config, and checks each and every parent directory through `FileFacts`
  (owner uid 0, not a symbolic link, not writable by others, group write only for group
  0 or macOS `admin`, sticky root-owned directories allowed). Any problem makes
  `install` refuse (`--force` turns it into a warning; `print` and `--dry-run` only
  warn). The definition is written with the real paths. `FileFacts` is an interface,
  so the check is unit-tested with a fake file system on every OS.
- **`WindowsTrust`**: location-only warnings when the runtime, JAR or config is outside
  `%ProgramFiles%`, `%ProgramFiles(x86)%` and `%SystemRoot%`, and when the config is
  under `%ProgramData%`. ACLs are not read.

`ConfigLookup` gives system scope its own candidate list (`APPLOGGER_CONFIG`, system
config directory, `<appHome>/conf`), and `--run-as` adds `User=`/`Group=` (systemd) or
`UserName`/`GroupName` (launchd) to the spec. Windows system-scope definitions add the
JVM flag `-Xrs`; the native service script also sets `sc.exe failureflag 1`.

## Multi-release JAR and the FFM host

```text
applogger.jar
├─ META-INF/MANIFEST.MF          Main-Class, Multi-Release: true, Enable-Native-Access: ALL-UNNAMED
├─ com/yarlis/applogger/…        Java 17 classes (including the NativeServiceHost stub)
└─ META-INF/versions/22/
   └─ com/yarlis/applogger/service/windows/NativeServiceHost.class   FFM implementation
```

Java 17–21 load only the root classes. Java 22+ load the class under
`META-INF/versions/22/` instead of the stub. Both classes expose the same API
(`isSupported()`, `run(name, body)`), so the rest of the code does not know which one it
has. The overlay is compiled with `--release 22` only when the build runs on JDK 22+;
CI and releases build with JDK 25.

The FFM implementation is described in
[SERVICES.md](SERVICES.md#how-the-native-windows-service-works).

## Build and CI

`build/Build.java` is a single-file Java program run directly by the JDK
(`java build/Build.java …`). Targets run in dependency order:

| Target | Does |
|---|---|
| `clean` | Delete `out/`. |
| `compile` | `javac --release 17 -Xlint:all -Werror` into `out/classes`; resources; `version.properties`. On JDK 22+, the overlay into `out/classes-22`. |
| `jar` | Multi-release `out/applogger.jar`. |
| `test` | Compile tests, run `testkit.TestMain` in a forked JVM against the JAR. |
| `dist` | `jdeps` check (only the three allowed modules), `jlink` runtime, launchers, example config, licence files, archive and `.sha256`. The `.tar.gz` is written by `Build.java` itself (ustar, every entry `0:0`, sorted, one timestamp, no gzip timestamp), so it is reproducible with `SOURCE_DATE_EPOCH` and extracts root-owned with `sudo tar`. |

The test kit (`src/test/java/.../testkit`) replaces JUnit: `@Test` methods in classes
named `*Test`, `Assert`, `Assume` (skip), `Temp` (temporary files), and `TestMain`
(runner with a 60 s timeout per test and a name filter).

GitHub Actions workflows:

| Workflow | Jobs |
|---|---|
| `ci.yml` (push to `main`, pull requests) | **build** on six runners (Linux x64/arm64, macOS arm64/x64, Windows x64/arm64): `java build/Build.java all dist`, smoke test of the bundled launcher (`ci/smoke.sh`, `ci/smoke.ps1`), service end-to-end tests (`ci/e2e-service.sh` for user and system scope, `ci/e2e-service.ps1` for native, task and user). **compat**: the test suite on Java 17 and 21 on Linux, macOS and Windows. **docker**: build the image and test it against a mounted log. **ci-ok**: single required check. |
| `release.yml` (tags `vX.Y.Z`) | Verify the tagged commit is on `main` and the tag matches `VERSION`, build and smoke-test the six archives with `SOURCE_DATE_EPOCH` from the tagged commit, then publish a GitHub Release with the archives, their `.sha256` files, `applogger-<version>.jar` and a combined `SHA256SUMS`, and publish the npx launcher `@app-logger/app-logger` to npm with trusted publishing (OIDC, provenance, no stored token). |

`jlink` cannot cross-link to another OS or CPU, which is why every archive is built on
its own runner.
