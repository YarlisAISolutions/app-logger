# App Logger — Engineering Specification (v0.1)

> Status: **authoritative contract** for v0.1. Every module is built against this
> document. If something here is wrong, change the spec first, then the code.

## 1. Product

**App Logger** tails the last *N* lines of any application's log files on a
schedule and serves them over HTTP. It runs on any OS that runs Java, in the
foreground or as an always-on background service, and has **zero third-party
dependencies** — at runtime, at build time and in tests. A JDK is the only tool.

| | |
|---|---|
| Name | App Logger |
| Command | `applogger` |
| Repo | `YarlisAISolutions/app-logger` |
| Java package | `com.yarlis.applogger` |
| License | Apache-2.0 |
| Baseline | Java 17 (plain JAR). Release archives bundle a jlink runtime (Java 25). |
| Default port | `8765`, bound to `127.0.0.1` |

### Hard rules

1. **No third-party libraries.** Only `java.base`, `jdk.httpserver`, `jdk.charsets`.
   No Maven, Gradle, JUnit, logging frameworks, JSON libraries. Nothing is downloaded.
2. **Main sources compile with `javac --release 17`.** Records, text blocks, switch
   expressions and `instanceof` patterns are fine. No preview features.
3. **Cross-platform by construction.** Never hard-code a path separator or line
   separator. Windows paths containing backslashes and spaces must work everywhere.
4. **Secure by default.** Loopback bind, no anonymous access on other interfaces,
   HTTP clients can never choose a filesystem path.
5. **Bounded resources.** Never read a whole log file. Cap bytes scanned, line
   length, lines per source and number of sources.

## 2. Repository layout and ownership

```text
app-logger/
├─ VERSION                               single line, e.g. 0.1.0
├─ build/Build.java                      JDK-only build (DevOps)
├─ src/main/java/com/yarlis/applogger/
│   ├─ App.java                          application lifecycle (Core)
│   ├─ Version.java                      (Lead — done)
│   ├─ cli/                              Main + commands (Core)
│   ├─ config/                           config model + parser (Core)
│   ├─ tail/                             tail reader + glob (Core)
│   ├─ scan/                             scheduler + snapshots (Core)
│   ├─ http/                             HTTP server + JSON API (Core)
│   ├─ util/                             Log, Platform (Lead — done); Json etc. (Core)
│   └─ service/                          OS service management (Platform)
│       └─ windows/NativeServiceHost     base stub (Lead — done)
├─ src/main/java22/…/service/windows/NativeServiceHost.java   FFM overlay (Lead)
├─ src/main/resources/com/yarlis/applogger/web/   dashboard assets (Designer)
├─ src/test/java/com/yarlis/applogger/
│   ├─ testkit/                          Test, Assert, Assume, Temp, TestMain (Lead — done)
│   └─ …/*Test.java                      tests, same package as the code under test
├─ src/dist/bin/applogger, applogger.bat launchers (DevOps)
├─ src/dist/conf/applogger.conf.example  annotated example config (Core)
├─ skills/app-logger/                    agent skill: SKILL.md + references/ (§12)
├─ install.sh, install.ps1               one-line installers (§12)
├─ .claude-plugin/                       Claude Code plugin + marketplace manifests (§12)
├─ AGENTS.md, CLAUDE.md                  project rules for coding agents (identical below the title)
├─ ci/                                   smoke, installer + service e2e scripts (DevOps, Platform)
├─ brand/                                logo, palette, brand guide (Designer)
├─ docs/                                 SPEC.md, RESEARCH.md, guides
└─ .github/workflows/                    ci.yml, release.yml (DevOps)
```

**Only edit files you own.** If you need a change in someone else's area, note it
in your final report instead of editing.

When compiling by hand, write class files to a private directory such as
`/tmp/<role>-out`, never into the repository, so parallel work does not collide.

```text
# compile main + tests by hand and run the tests
javac --release 17 -Xlint:all -d /tmp/<role>-out/classes $(find src/main/java -name '*.java')
cp -r src/main/resources/. /tmp/<role>-out/classes/
javac --release 17 -cp /tmp/<role>-out/classes -d /tmp/<role>-out/test $(find src/test/java -name '*.java')
java -cp /tmp/<role>-out/classes:/tmp/<role>-out/test com.yarlis.applogger.testkit.TestMain [substring-filter]
```

## 3. Configuration file

File name `applogger.conf`. INI-like, parsed by our own parser (not
`java.util.Properties`, because backslashes in Windows paths must be literal).

```ini
# App Logger configuration

[server]
host = 127.0.0.1
port = 8765
token =
allow-anonymous = false
dashboard = true
cors-origin =

[defaults]
lines = 200
interval = 2m
charset = UTF-8
max-line-length = 8192
max-scan-bytes = 16MB
match = newest
max-files = 10
follow-symlinks = false

[log]
level = info
file =
max-size = 5MB
keep = 3

[source:tomcat]
label = Tomcat (catalina)
path = C:\Program Files\Apache\Tomcat 10\logs\catalina.*.log
lines = 500
interval = 1m
include = ERROR|WARN|Exception
exclude = HealthCheck
```

### Syntax

- UTF-8 text. A leading BOM is ignored. Lines end with `\n` or `\r\n`.
- Blank lines and lines whose first non-blank character is `#` or `;` are ignored.
  **There are no inline comments** — `#` inside a value is part of the value.
- `[section]` starts a section. Section names are case-insensitive, except the
  source name in `[source:<name>]`, which is case-sensitive.
- `key = value`: split at the **first** `=`; key and value are trimmed. Keys are
  case-insensitive. Backslashes are literal. No quoting, no escapes, no line
  continuation. An empty value means "not set".
- `${NAME}` expands to environment variable `NAME`, else system property `NAME`.
  `${NAME:-fallback}` uses the fallback when unset. An unset variable without a
  fallback is a config error. `$$` is a literal `$`. Expansion applies to values only.
- A value that starts with `~/` or `~\` (or is exactly `~`) has `~` replaced by the
  user's home directory — for `path` and `[log] file` only.
- Unknown sections or keys, duplicate keys in a section, and duplicate source names
  are config errors (reported with file name and line number). Fail fast, never guess.
- The file must be valid UTF-8 and at most 1 MB.
- `applogger setup` and `applogger init` write the file owner-only (mode `600`) on
  POSIX file systems and refuse to write through a symbolic link. On Windows the file
  inherits the folder's ACL.

### Keys

| Section | Key | Type | Default | Notes |
|---|---|---|---|---|
| `server` | `host` | string | `127.0.0.1` | Bind address. `0.0.0.0` / `::` for all interfaces. |
| | `port` | int 0–65535 | `8765` | `0` = ephemeral (tests). |
| | `token` | string | — | Shared secret: 8–256 printable ASCII characters without spaces (0x21–0x7E). |
| | `allow-anonymous` | bool | `false` | Must be `true` to bind a non-loopback host without a token. |
| | `dashboard` | bool | `true` | Serve the web UI at `/`. |
| | `cors-origin` | string | — | If set, sent as `Access-Control-Allow-Origin`. Requires `token` (config error otherwise). |
| `defaults` | `lines` | int 1–10000 | `200` | Last *N* lines per file. |
| | `interval` | duration | `2m` | Scan period. Min `200ms`, max `24h`. |
| | `charset` | charset name | `UTF-8` | Must be supported by the JVM. |
| | `max-line-length` | int 64–1048576 | `8192` | Characters; longer lines are cut and end with `…`. |
| | `max-scan-bytes` | size | `16MB` | Max bytes read from the end of one file per scan. `4KB`–`1GB`. |
| | `match` | `newest`\|`all` | `newest` | For glob paths: tail the most recently modified match, or all matches. |
| | `max-files` | int 1–50 | `10` | With `match = all`: newest N matches. |
| | `follow-symlinks` | bool | `false` | Tail a file whose final path component is a symbolic link. See §4. |
| `log` | `level` | `debug`\|`info`\|`warn`\|`error` | `info` | App Logger's own log. |
| | `file` | path | — | Unset: stderr only. |
| | `max-size` | size | `5MB` | Rotate when exceeded. Min `1KB`. |
| | `keep` | int 0–20 | `3` | Rotated files kept. |
| `source:<name>` | `path` | path or glob | **required** | |
| | `label` | string | name | Display name. |
| | `lines`, `interval`, `charset`, `max-line-length`, `max-scan-bytes`, `match`, `max-files`, `follow-symlinks` | | from `[defaults]` | Per-source override. |
| | `include` | regex | — | Keep only lines where the regex **finds** a match. |
| | `exclude` | regex | — | Drop lines where the regex finds a match. Applied after `include`. |

- Source name: `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`. At least 1 and at most 100 sources.
- Durations: `<number><unit>` with unit `ms`, `s`, `m`, `h`, `d`; a bare number is seconds.
- Sizes: `<number>` bytes or with `B`, `KB`, `MB`, `GB` (powers of 1024), case-insensitive.
- Booleans: `true/false/yes/no/on/off/1/0`, case-insensitive.
- Relative `path` values resolve against the config file's directory.
- `include`/`exclude` run on untrusted text with a time budget (see §4).

### Config file lookup (first that exists)

1. `--config <file>`
2. env `APPLOGGER_CONFIG`
3. `./applogger.conf`
4. `Platform.dirs().userConfig()/applogger.conf`
5. `Platform.dirs().systemConfig()/applogger.conf`
6. `<appHome>/conf/applogger.conf` (when running from a release archive)

`--config` and `APPLOGGER_CONFIG` accept a leading `~`; a file they name is used even
if it does not exist (so the error says "file not found"). Service commands for
**system scope** use only 1, 2, 5 and 6 — never `./applogger.conf` or the user config
directory, because the service runs as root/LocalSystem (§8).

## 4. Tailing

### Paths and globs

A `path` is a glob if it contains any of `* ? [ {`. Otherwise it is a literal file.

- Own glob implementation (no `FileSystem.getPathMatcher`, whose syntax differs on
  Windows). Matching is done on a **normalised, `/`-separated** path string.
- Both `/` and `\` are accepted as separators in the configured pattern on every OS.
- `*` matches within one path segment, `?` one character, `**` any number of
  segments, `[abc]`/`[a-z]`/`[!a]` character classes, `{a,b}` alternatives.
- The fixed prefix up to the last separator before the first glob character is the
  base directory; walk at most 8 levels below it and at most 100,000 entries; never
  enter symlinked directories below the base. The base directory itself may be (or
  pass through) a symbolic link; it is resolved first.
- Case-insensitive matching on Windows, case-sensitive elsewhere.
- Only regular files match. A match that is a symbolic link is skipped unless
  `follow-symlinks = true`. `match = newest` → the single match with the latest
  modification time (ties: lexicographically greatest path). `match = all` → the
  `max-files` newest matches, ordered newest first. A match that disappears during
  the walk is skipped; a match whose modification time cannot be read (for example
  permission denied) is kept and ranks oldest, so it never hides readable matches
  and reports its own per-file error when it is read.

### Symbolic links — `follow-symlinks`

Default `false`. Whoever can write a tailed directory decides which names exist in it;
if App Logger followed links, a service running as root would serve any file that
person links to (for example `/etc/shadow`). With `false`:

- a literal `path` whose final component is a symbolic link is a source `error`:
  `<path> is a symbolic link; set follow-symlinks = true for this source if you trust it`;
- symlinked glob matches are skipped;
- the file is opened with `NOFOLLOW_LINKS` and re-checked after opening, so a link
  swapped in between resolution and open is refused too.

Directories in the path above the file (and a glob's base directory) may be links
either way. With `true`, links to regular files are read.

### Reading the last N lines — `TailReader`

- Open with `FileChannel.open(path, READ)` (on Windows this shares read/write/delete,
  so the application being tailed can still write and rotate). **Never** use
  `RandomAccessFile` or `FileInputStream`.
- Read **backwards** from EOF in 64 KiB chunks until N lines are collected, the
  start of file is reached, or `max-scan-bytes` have been read.
- Line terminator is `\n`; a trailing `\r` is stripped. A final line without a
  terminator counts as a line. A trailing terminator at EOF does not create an
  empty last line. Interior empty lines are kept.
- If the scan limit is hit before N lines were found, the partial oldest line is
  discarded and the result is flagged `truncated = true`.
- `include`/`exclude` are applied while scanning backwards, so "last 100 ERROR
  lines" keeps scanning until 100 matches (bounded by `max-scan-bytes`).
- Decode each line with the source charset; malformed input is **replaced**, never
  thrown. Lines longer than `max-line-length` characters are cut and get a trailing `…`.
- Byte-wise `\n` splitting is only valid for ASCII-compatible charsets. For
  `UTF-16*` / `UTF-32*` charsets use the slow path: decode a window from the end
  (aligned to the code-unit size) that starts at 256 KiB and grows ×4 only while more
  lines are needed, up to `min(size, max-scan-bytes, 64 MB)`, then split. `UTF-16` /
  `UTF-32` without a byte order read the BOM. A file containing only a BOM has no lines.
- `include`/`exclude` share a budget of **2 s of matching per file per scan**. When it
  is used up, the scan fails with `include/exclude took too long on a line; simplify
  the pattern (avoid several .* and nested repetition)` (a `StackOverflowError` in the
  regex engine is reported the same way).
- The file can change while being read. Capture `size` once at open; never read
  past it; tolerate short reads and a file that shrank (treat as truncated → re-read
  from the new end). Rotation needs no special handling because every scan re-resolves
  the path and re-opens the file.
- Results are ordered oldest → newest.

## 5. Scanning

- `Scanner` owns a small daemon `ScheduledExecutorService`. Each source is scheduled
  with `scheduleWithFixedDelay(scan, 0, interval)`; the first scan runs immediately.
- A scan resolves the path, reads each matched file, and publishes an immutable
  `SourceSnapshot` through an `AtomicReference`. HTTP handlers only read snapshots.
- Each scan body runs on a fresh daemon thread (`applogger-scan-worker-N`); the
  scheduler thread waits at most **30 s**. On timeout the worker is interrupted and
  abandoned and the source becomes `error`: `scan timed out after 30 s (blocked
  reading <path>)`. While that worker has not finished no new worker is started for the
  source; scans report `previous scan is still blocked (reading <path>)` until it ends.
  "Finished" means the scan body has returned, not that the thread has exited, so a
  scan that starts right behind another is never refused. If a worker thread cannot be
  started at all, that one scan is `error`: `could not start the scan worker: <reason>`,
  and the next scan tries again.
  Each source therefore holds at most one stuck thread.
- `refresh` (HTTP `?refresh=true`) runs a scan synchronously under the per-source
  lock. If a scan of that source is already running, the caller waits up to 3 s for
  that scan's result instead of starting another; at most 4 callers wait per source,
  further ones get the current snapshot immediately. Forced scans are limited
  to one per source per second, counted from the **end** of the previous forced scan;
  within that second the existing snapshot is returned. CLI `tail` scans once without
  the scheduler.
- A failing scan never kills the schedule: catch everything (any `Throwable`), publish
  an `error` snapshot — never keep a stale `ok` — and log at WARN **once per state
  change** (not on every interval).

Source `status`: `pending` (not scanned yet) · `ok` · `missing` (file absent or glob
has no match) · `error` (I/O or permission failure; `error` holds the message).

## 6. HTTP API

JDK `com.sun.net.httpserver.HttpServer`, one root context with our own router and
a pool of 32 daemon worker threads (idle workers time out). Before the first server
is created, these JDK properties are set unless the operator already set them:
`sun.net.httpserver.maxReqTime=10` (a request must be fully received within 10 s),
`sun.net.httpserver.maxRspTime=60` (a response must be read within 60 s),
`sun.net.httpserver.idleInterval=10` (idle keep-alive connections closed after 10 s),
`jdk.httpserver.maxConnections=512`. Request bodies are never read. Only `GET`,
`HEAD` (and `OPTIONS` when CORS is configured) are allowed; anything else is `405`
with an `Allow` header.

Requests the JDK rejects before the handler runs (for example a malformed request
line) get the JDK's own plain error page, without the headers listed below.

| Route | Auth | Response |
|---|---|---|
| `GET /` , `/index.html` | no | Dashboard HTML (404 JSON if `dashboard = false`) |
| `GET /assets/<file>` | no | Static file from classpath `/com/yarlis/applogger/web/<file>`; flat names only, `[A-Za-z0-9._-]+`; 404 if `dashboard = false`. Unknown names are truncated to 100 characters in the 404 message. |
| `GET /favicon.ico` | no | 302 to `/assets/favicon.svg` |
| `GET /api/v1/health` | no | `{"status":"UP","version":"0.1.0"}` |
| `GET /api/v1/info` | yes | name, version, startedAt, uptimeSeconds, java, os, pid, configFile, sourceCount, authRequired |
| `GET /api/v1/sources` | yes | `{"sources":[ summary… ]}` |
| `GET /api/v1/sources/{name}` | yes | Full snapshot (JSON) |
| `GET /api/v1/sources/{name}/text` | yes | `text/plain; charset=utf-8` |

Query parameters for the two source routes:

| Param | Meaning |
|---|---|
| `lines=<n>` | Return only the last *n* lines per file (1 … configured `lines`). |
| `q=<text>` | Keep only lines containing `text`, case-insensitive substring (not a regex). Max 200 code points. Applied before `lines`. |
| `refresh=true` | Scan now before answering (rate-limited, see §5). |
| `format=text` | On the JSON route: same as `/text`. |

Invalid parameter values → `400`.

### JSON shapes

Summary (in `/api/v1/sources`):

```json
{ "name": "tomcat", "label": "Tomcat (catalina)",
  "path": "/opt/tomcat/logs/catalina.*.log",
  "status": "ok", "error": null,
  "scannedAt": "2026-12-09T23:40:00.120Z", "nextScanAt": "2026-12-09T23:41:00.120Z",
  "scanDurationMs": 3, "intervalMs": 60000, "linesRequested": 500,
  "fileCount": 1, "lineCount": 500 }
```

Full snapshot = summary fields plus:

```json
"files": [ {
  "file": "/opt/tomcat/logs/catalina.2026-12-09.log",
  "size": 123456, "modifiedAt": "2026-12-09T23:39:58Z",
  "lineCount": 500, "truncated": false, "error": null,
  "lines": [ "oldest line", "…", "newest line" ]
} ]
```

- Timestamps are ISO-8601 UTC (`Instant.toString()`); unknown values are JSON `null`.
- `lineCount` reflects the lines actually returned after `q`/`lines`.
- Text format: lines joined with `\n`, trailing `\n`. With more than one file, each
  block is preceded by `==> <file> <==` and blocks are separated by a blank line
  (like `tail`). Control characters (C0 except TAB, DEL, C1) in lines, file names
  and messages are replaced with U+FFFD, so log content cannot carry terminal escape
  sequences; `applogger tail` does the same. A non-`ok` source returns a one-line
  plain-text message: `pending` → `503` with `Retry-After: 1`, `missing` → `404`,
  `error` → `500`.
- Errors: `{"error":"<code>","message":"<human text>"}` with codes `bad_request` 400,
  `unauthorized` 401, `forbidden` 403, `not_found` 404, `method_not_allowed` 405,
  `internal_error` 500. On the JSON route a source with status `missing` or `error`
  still answers `200` with its status and an empty `files` array.

### Security

- **Auth**: when `token` is set, every "yes" route requires
  `Authorization: Bearer <token>` or header `X-AppLogger-Token: <token>`. Compare
  with `MessageDigest.isEqual`. Failure → `401` + `WWW-Authenticate: Bearer`.
  Tokens are never accepted in the query string and never logged.
- **Bind guard**: a non-loopback `host` without a token is refused at startup unless
  `allow-anonymous = true` (then log a WARN). In ad hoc mode (`run --file`) a
  non-loopback `--host` always needs a token.
- **Proxy guard**: when no token is configured, requests carrying `Forwarded`,
  `X-Forwarded-For`, `X-Forwarded-Host` or `X-Real-IP` get `403`: `anonymous access is
  only for direct local clients; set [server] token to use App Logger behind a proxy`.
- **CORS** requires a token (config error otherwise).
- **Host header check** (DNS-rebinding defence): when no token is configured and
  the bind address is loopback, the `Host` header's hostname must be `localhost`,
  `127.0.0.1`, `[::1]` or the configured `[server] host` value itself (so a server
  bound to another loopback address such as `127.0.0.2` answers under that address)
  — otherwise `403` with `Host header must be localhost, 127.0.0.1 or [::1]` (the
  message also names the configured value when it is another one). The comparison is
  textual; no name is ever resolved.
- Headers on every response App Logger generates: `X-Content-Type-Options: nosniff`,
  `Cache-Control: no-store`, `Referrer-Policy: no-referrer`. Dashboard HTML adds
  `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'` — so the
  dashboard uses **no inline script or style**; everything lives in `/assets/`.
- The router rejects any path containing `..`, `\`, `%2e`, `%2f`, `%5c` or a NUL.
- Unknown source names → `404`. A source name is never used to build a file path.
- All output is JSON-escaped by `util.Json`; control characters < 0x20 are
  `\u00XX`-escaped; invalid surrogates are replaced with U+FFFD.

## 7. CLI

```text
applogger [command] [options]

  setup    [--config FILE]            Interactive first-run wizard
  init     [--config FILE] [--force]  Write an annotated example config
  run      [--config FILE] [--log-file FILE] [--window HH:MM-HH:MM [--days LIST]]
           or ad hoc: --file PATH [--file PATH…] [--lines N] [--interval D]
                      [--port P] [--host H] [--token T]
  check    [--config FILE]            Validate config, resolve paths, print a table
  tail     [--config FILE] <source> | --file PATH [--lines N]
                                      Print the last lines once and exit
  service  <install|uninstall|start|stop|restart|status|print> …   (see §8)
  start | stop | restart  [--scope user|system] [--name NAME]
                                      Short for service start|stop|restart
  skill    <list|install|uninstall|show> …   Install the agent skill (see §12)
  upgrade  [--check] [--version X.Y.Z] [--base-url URL]
                                      Install the newest release in place (also: update)
  version                             Print version, Java, OS
  help     [command]
```

- Entry point: `com.yarlis.applogger.cli.Main.main(String[])`. `Main` must also expose
  `public static int execute(String[] args, InputStream in, PrintStream out, PrintStream err)`
  that **never calls `System.exit`** (tests call it). `main` = `System.exit(execute(…))`,
  except that `run` blocks until shutdown.
- No arguments: if a config file is found → `run`; else if `System.console() != null`
  → `setup`; else print help and return 2.
- On Unix, standard output and error are always UTF-8 (independent of the locale).
- `run` ad hoc: `--token` falls back to the environment variable `APPLOGGER_TOKEN`
  (command-line arguments are visible to other local users). A non-loopback `--host`
  without a token is a usage error. Bind failures distinguish "the port is already in
  use" from an address that is not on this machine.
- `run --window HH:MM-HH:MM [--days LIST]` (both forms of `run`) limits the run to a
  **run window** (`util.RunWindow`): local wall-clock time, start inclusive, end
  exclusive; an end before the start crosses midnight and belongs to its start day;
  `LIST` is `daily` (default) or comma-separated days and ranges (`mon-fri`,
  `mon,wed,sat`, `fri-mon`). Start equal to end, an invalid time or day, and `--days`
  without `--window` are usage errors. Outside the window `run` logs why and returns
  `0` without binding the port. Inside it, a daemon thread checks the clock at least
  every 20 s and closes the `App` when the window has ended; `run` then returns `0`.
  Exit code `0` in both cases is what keeps service managers from restarting it.
- `help service` prints the full `service` help (owned by `ServiceCli`).
- `OutOfMemoryError` → exit 1 with advice to lower `lines`/`max-scan-bytes` or raise
  `-Xmx` through `APPLOGGER_JAVA_OPTS`.
- Exit codes: `0` success · `1` runtime failure · `2` usage or config error.
- `--help`/`-h` on any command prints that command's help; `--version`/`-V` = `version`.
- Options accept `--name value` and `--name=value`.
- `run` installs a shutdown hook that closes the `App`; logs
  `App Logger <version> listening on http://<host>:<port>` once ready.
- `service …` delegates to `com.yarlis.applogger.service.ServiceCli.run(List<String>, PrintStream out, PrintStream err)`.
- `start`, `stop` and `restart` are shortcuts: `applogger start ARGS` is exactly
  `applogger service start ARGS` (same options, output and exit codes), likewise `stop`
  and `restart`. They control an installed service and never start App Logger in the
  foreground (`run` does that). `help start|stop|restart` and `--help` on them print
  their own short help.
- `upgrade` (alias `update`), `cli.UpgradeCommand`. App Logger never looks for
  updates by itself; only this command contacts the release server.
  - The release base is `--base-url`, else `APPLOGGER_BASE_URL`, else
    `https://github.com/YarlisAISolutions/app-logger/releases`: an `https` URL, a
    `file://` URL or a local directory. Plain `http` is a usage error.
  - Without `--version`, the target is the newest version named in
    `<base>/latest/download/SHA256SUMS` (`applogger-<version>.jar` and
    `applogger-<version>-<os>-<arch>.tar.gz|zip` lines; at most 256 KiB is read, with
    10 s connect and 20 s read timeouts). Target not newer than the running version:
    print `App Logger <v> is up to date` and return `0`. `--version X.Y.Z` (a leading
    `v` is accepted) names any release, older ones included, and needs no lookup.
  - `--check` prints `App Logger <new> is available (installed: <old>).` and how to
    install it, changes nothing, returns `0`.
  - Running from a release archive (`Platform.appHome()`) on Linux or macOS: it runs
    the **bundled installer** with `sh` (`install.sh --dir <appHome> --version <target>
    --no-path-update --quiet`, plus `--bin-dir <dir>` when an `applogger` symbolic link
    to this install's launcher is found on `PATH`, in `~/.local/bin` or in
    `/usr/local/bin`, and `--base-url` when one was given). The installer downloads,
    verifies the SHA-256, checks that the new version runs, and swaps the directory;
    `conf/applogger.conf` is kept. Installer exit `0` → return `0` and remind that a
    running service needs `applogger restart`; otherwise return `1`. Without write
    access to the install directory it returns `1` before downloading.
  - Windows archive, plain JAR, compiled classes: a running program cannot replace
    itself there, so it prints the exact steps (stop the service, the `install.ps1`
    line with `-InstallDir` and `-Version`, start; or the JAR's download URL) and
    returns `1`.
  - A failed lookup returns `1` and prints the one-line installer for this install.
- `setup` asks: log file path(s) (+ name, lines, interval for each), HTTP port,
  bind scope (this machine only / all interfaces → generates and prints a random
  32-char token), where to save the config, then **run mode**: (1) run now in the
  foreground, (2) install as a background service for this user, (3) install as a
  system service (needs admin/sudo), (4) save only. Mode 2 calls `ServiceCli`.
  Before installing a service (modes 2 and 3 as root) it asks **when the service
  should run**: (1) always, (2) on demand, (3) on a schedule, which asks for the hours
  (default `08:00-18:00`) and days (default `mon-fri`) and repeats on invalid input;
  the answer is passed as `--start …` (and `--window`/`--days`).
  The default save location is the user config directory, or the system config
  directory when the wizard runs as root/elevated. Mode 3 calls `ServiceCli` only when
  running as root/elevated; otherwise it saves the config and prints the exact
  commands (copy the file to the system config directory owned by root, then
  `service install --scope system`). All prompts read from the supplied `InputStream`
  so the wizard is testable.
- App Logger's own log (`util.Log`): when rotating the log file fails (on Windows
  another program may hold it open), it keeps writing to the current file and retries
  a minute later.

### Application lifecycle contract (used by CLI, tests and the service host)

```java
package com.yarlis.applogger;

public final class App implements AutoCloseable {
    /** Load config, start scanner and HTTP server. Returns once listening. */
    public static App start(java.nio.file.Path configFile) throws Exception;
    public static App start(com.yarlis.applogger.config.Config config) throws Exception;
    public int port();                 // actual bound port (useful when port = 0)
    public void awaitTermination() throws InterruptedException;   // returns after close()
    @Override public void close();     // idempotent, stops HTTP + scanner within ~2s
}
```

`App.start` applies the `[log]` section via `Log.configure(level, file, maxSize, keep)`.

## 8. Background service — package `com.yarlis.applogger.service`

```text
applogger service install   [--scope user|system] [--name NAME] [--config FILE] [--mode auto|native|task]
                            [--start always|on-demand|scheduled] [--window HH:MM-HH:MM] [--days LIST]
                            [--run-as USER[:GROUP]] [--force] [--dry-run]
applogger service uninstall [--scope …] [--name NAME]
applogger service start|stop|restart|status [--scope …] [--name NAME]
applogger start|stop|restart                [--scope …] [--name NAME]                          # same as service start|stop|restart
applogger service print     [--scope …] [--name NAME] [--config FILE] [--mode …] [--run-as …]
                            [--start …] [--window …] [--days …]                                  # change nothing
```

- Default scope `user`; default name `applogger`. `--mode` is Windows-only.
- Service names: 1–32 characters, `[A-Za-z0-9][A-Za-z0-9._-]{0,31}`.
- `status` exit codes: `0` running, `3` stopped, `4` not installed, `1` unknown.
- **Start mode** (`--start`, `install` and `print` only; `StartMode`, carried in
  `ServiceSpec.startMode()` and `ServiceSpec.window()`):
  - `always` (default): enabled at boot/login, started by `install`, restarted when it
    stops unexpectedly.
  - `on-demand`: registered but neither enabled nor started; runs from `service start`
    until `service stop` or a restart of the machine. systemd: unit written, not
    enabled (an earlier install is `disable --now`d). launchd: `RunAtLoad` false,
    `KeepAlive` = `{Crashed: true}`, bootstrapped but not kickstarted
    (`SuccessfulExit` must not be used here: launchd treats it as run-at-load).
    Windows service: `-StartupType Manual`, no `Start-Service`. Windows task: no
    `<Triggers>` element, no `schtasks /Run`.
  - `scheduled`: needs `--window`; `--window` alone implies it; `--window`/`--days`
    with another mode is a usage error. The service command line gets
    `--window <HH:MM-HH:MM> --days <list>` (§7), so App Logger ends itself with exit
    code 0 outside the window. `service stop` leaves the schedule armed on systemd and
    Windows; on launchd it unloads the job, so the next window start is skipped until
    `service start`, a boot or a login. The OS starts it at boot/login and at each window
    start: systemd `<name>.timer` (`SystemdTimer.render`: `OnCalendar=[Mon,…] *-*-*
    HH:MM:00`, `Persistent=true`, `WantedBy=timers.target`; enabled together with the
    unit; removed by `uninstall` and by a later install with another mode); launchd
    `StartCalendarInterval` (one dict per day, Sunday = 0; a single dict without
    `Weekday` for every day), `RunAtLoad` true, `KeepAlive` = `{SuccessfulExit:
    false}`; Windows task: a `CalendarTrigger` with `ScheduleByWeek` next to the
    boot/logon trigger. Windows system scope uses Task Scheduler for a scheduled
    service (the SCM has no schedule); `--mode native` with it is a usage error.
  - `install` and `--dry-run` print a `Starts:` line; an on-demand install prints "It
    is not running." and the `service start` command.
- **Windows, system scope, one mechanism**: when elevated, `install` asks the other
  mechanism (native service / task) for its status and uninstalls it first if it holds
  a service of that name.
- `--run-as USER[:GROUP]` (Linux/macOS, system scope only; `install` and `print`):
  run the service as that account — systemd `User=`/`Group=`, launchd
  `UserName`/`GroupName`. Default root. `install` prints a `Runs as:` line and a note
  that the account must be able to read the config and every log.
- **System-scope config lookup**: `--config`, `APPLOGGER_CONFIG`, the system config
  directory, `<appHome>/conf` — never `./applogger.conf` or the user config directory.
  A missing `APPLOGGER_CONFIG` file is an error.
- **System-scope trust check (Linux/macOS)**: `install` refuses unless the Java
  executable, the JAR, the config file and every parent directory are owned by root,
  are not symbolic links, and are not writable by group (other than group 0, or
  `admin` (gid 80) on macOS) or others (sticky root-owned directories such as `/tmp`
  are accepted). The message lists each failing path with owner and mode. `--force`
  installs anyway with a warning; `print` and `--dry-run` only warn. The definition
  uses the real (symlink-free) paths.
- **System-scope location warnings (Windows)**: warn when the Java runtime, JAR or
  config is outside `%ProgramFiles%`, `%ProgramFiles(x86)%` or `%SystemRoot%` (with an
  `icacls` command to check), and when the config is under `%ProgramData%`, which Users
  can read (with an `icacls … /inheritance:r /grant:r Administrators:F SYSTEM:F`
  command). ACLs themselves are not inspected.
- Helper programs are run by absolute path: `%SystemRoot%\System32\{sc,schtasks,whoami,cmd}.exe`,
  Windows PowerShell under `System32\WindowsPowerShell\v1.0`, and `systemctl`,
  `launchctl`, `id` from their standard locations.
- `install` requires an existing config file; it is passed to the service as an
  **absolute** path. Install is idempotent (re-install replaces the definition) and
  also enables start-at-boot/login and starts the service now.
- `system` scope needs root (Unix) or an elevated prompt (Windows); otherwise fail
  with a clear message telling the user exactly what to run.
- The service runs
  `<java> <jvmArgs> -jar <appJar> run --config <abs config> [--log-file <file>]`
  where `<java>` = `Platform.javaExecutable()`, `<appJar>` = `Platform.appJar()`,
  `<jvmArgs>` = `Platform.defaultJvmArgs()`. Refuse to install when `appJar()` is
  not a `.jar` file (running from a classes directory).

| OS | Scope | Mechanism | Definition location |
|---|---|---|---|
| Linux | system | systemd unit (root, or `--run-as`) | `/etc/systemd/system/<name>.service` |
| Linux | user | systemd user unit | `${XDG_CONFIG_HOME:-~/.config}/systemd/user/<name>.service` |
| macOS | system | launchd LaunchDaemon (root, or `--run-as`) | `/Library/LaunchDaemons/com.yarlis.applogger[.<name>].plist` |
| macOS | user | launchd LaunchAgent | `~/Library/LaunchAgents/com.yarlis.applogger[.<name>].plist` |
| Windows | system | **native Windows service** (SCM) on Java 22+, else Task Scheduler `ONSTART` as SYSTEM | service `AppLogger[-<name>]` / task `\AppLogger\<name>` |
| Windows | user | Task Scheduler `ONLOGON` for the current user | task `\AppLogger\<name>` |
| other | — | not supported; `print` shows a generic `nohup` recipe | |

The launchd label / Windows service name omit the suffix when the name is the
default `applogger`.

Design rules:

- **Pure renderers** produce the definition text and are unit-tested on every OS:
  `SystemdUnit.render(spec)`, `SystemdTimer.render(spec)`, `LaunchdPlist.render(spec)`,
  `WindowsTaskXml.render(spec)`, `WindowsServiceScript.render(spec)`.
- All external commands go through a `CommandRunner` interface (ProcessBuilder
  implementation + a fake for tests) with a timeout and captured output.
- systemd: `Restart=on-failure`, `RestartSec=5`, `NoNewPrivileges=true`,
  `SuccessExitStatus=143` (the JVM's exit code on SIGTERM), `After=network.target`;
  `WantedBy=multi-user.target` (system) or `default.target` (user).
  `ProtectSystem=full` is set for **system scope only** — file-system namespacing
  is not reliably available to user units. User scope prints the `loginctl
  enable-linger` hint. Output goes to the journal.
- launchd: `RunAtLoad`, `KeepAlive`, `ProcessType=Background`,
  `StandardOutPath`/`StandardErrorPath` in `Platform.dirs()` log dir;
  `launchctl bootstrap|bootout|kickstart|print` with the `gui/<uid>` or `system` domain.
- Windows Task Scheduler: always register from an XML definition (UTF-16) so that
  `ExecutionTimeLimit` is `PT0S` (no 3-day kill), restart-on-failure is set and
  the `schtasks /TR` command-length limit does not apply. Use `javaw.exe` for user scope so no
  console window appears. Pass `--log-file`. System scope adds `-Xrs`. The temporary
  XML file gets a random name.
- Windows native service: created through a PowerShell script passed with
  `-EncodedCommand` (UTF-16LE Base64) so no Win32 argument quoting is involved;
  `sc.exe failure` (restart after 5 s, 5 s, 60 s; reset after a day) and
  `sc.exe failureflag 1` restart it on a crash and after a failed start. The service binary path runs
  `<java> --enable-native-access=ALL-UNNAMED <jvmArgs> -Xrs -jar <jar> service run-native --name <svc> --config <cfg> --log-file <log>`.
  `-Xrs` keeps a JVM in session 0 alive when an interactive user logs off.
  `service run-native` (hidden command) calls:

```java
package com.yarlis.applogger.service.windows;

public interface ServiceBody { AutoCloseable start() throws Exception; }

public final class NativeServiceHost {
    /** true only on Windows with Java 22+ (multi-release overlay present). */
    public static boolean isSupported();
    /** Connects to the SCM, runs body, blocks until the service is stopped. Returns a process exit code. */
    public static int run(String serviceName, ServiceBody body);
}
```

## 9. Foundation already in the tree (do not rewrite)

- `util.Log` — `Log.info/warn/error/debug(...)`, `Log.configure(...)`, `Log.pinFile(...)`.
  Use it for all diagnostics. Never `System.out.println` outside CLI command output.
- `util.Platform` — OS/arch detection, `javaExecutable()`, `appJar()`, `appHome()`,
  `dirs()`, `defaultJvmArgs()`.
- `Version` — `Version.get()`.
- `testkit` — `@Test`, `Assert`, `Assume`, `Temp`, `TestMain`. Test classes are
  named `*Test`, have a public no-arg constructor, and each `@Test` method runs on a
  fresh instance with a 60 s timeout. Use `Temp.dir()` for files. Tests must pass on
  Windows, macOS and Linux and must not depend on network access beyond loopback.

## 10. Build, packaging, CI

- `java build/Build.java [clean] [compile] [test] [jar] [dist] [all]` — single-file
  Java program, no dependencies, works on Windows/macOS/Linux with JDK 17+.
- Outputs under `out/`: `classes/`, `classes-22/` (only when the build JDK ≥ 22),
  `test-classes/`, `applogger.jar`, `dist/applogger-<version>-<os>-<arch>/` and the
  archive (`.tar.gz` on Unix, `.zip` on Windows) plus `.sha256`. Both archive formats
  are written by `Build.java` itself (no system `tar`). Every `.tar.gz` entry is owned
  by `0:0`, so `sudo tar xzf … -C /opt` gives a root-owned tree; with
  `SOURCE_DATE_EPOCH` set, archives are byte-for-byte reproducible.
- JAR manifest: `Main-Class: com.yarlis.applogger.cli.Main`, `Multi-Release: true`,
  `Enable-Native-Access: ALL-UNNAMED`, `Automatic-Module-Name: com.yarlis.applogger`,
  `Implementation-Title: App Logger`, `Implementation-Version: <version>`.
  The build writes resource `com/yarlis/applogger/version.properties`
  (`version=…`, `built=…`, `commit=…`).
- Distribution layout:

```text
applogger-<version>-<os>-<arch>/
├─ bin/applogger            POSIX sh launcher
├─ bin/applogger.bat        Windows launcher
├─ lib/applogger.jar
├─ runtime/                 jlink image: java.base, jdk.httpserver, jdk.charsets
├─ conf/applogger.conf.example
├─ LICENSE, NOTICE, README.md
```

- `<os>` ∈ `linux`, `macos`, `windows`; `<arch>` ∈ `x64`, `arm64`.
- CI matrix: `ubuntu-latest`, `ubuntu-24.04-arm`, `macos-latest`, `macos-15-intel`,
  `windows-latest`, `windows-11-arm`. Each job builds, runs unit tests, builds the
  dist, smoke-tests the bundled launcher and runs the installer and the service
  end-to-end scripts. A compatibility job runs the test suite on Java 17 and 21, and
  a lint job runs `shellcheck` on the installer, the launcher and the CI scripts.
  Releases are published only from `vX.Y.Z` tags whose commit is on `main` and
  matches `VERSION`.
- The build copies `skills/app-logger/**` into the JAR under
  `com/yarlis/applogger/skill/app-logger/` and writes
  `com/yarlis/applogger/skill/index.txt` (one `/`-separated relative path per line,
  sorted). A missing `skills/app-logger/SKILL.md` fails the build.
- The build copies `install.sh` into the JAR as
  `com/yarlis/applogger/install/install.sh`; `applogger upgrade` runs that copy, so an
  upgrade executes no script from the network. A missing `install.sh` fails the build.

## 11. Brand

- Name **App Logger** (two words, title case). Command `applogger` in monospace.
- Tagline: **Tail any log. Any app. Any OS.**
- Palette: Tail Amber `#FFB020` (primary) · Signal Cyan `#00D9FF` (accent) ·
  Yarlis neutrals — BG `#0A0A0F`, Card `#1E293B`, Border `#334155`, Text `#F8FAFC`,
  Muted `#94A3B8`. Level colours: error `#F87171`, warn `#FBBF24`, info `#38BDF8`,
  debug `#94A3B8`.
- Type: Inter (UI) and JetBrains Mono (logs, code), with system fallbacks — the
  dashboard loads **no remote fonts or scripts**.
- Voice: direct, technical, confident. No filler.

## 12. Installers and agent skill

### One-line installers

`install.sh` (POSIX `sh`; macOS and Linux) and `install.ps1` (Windows PowerShell 5.1
and PowerShell 7) at the repository root. Documented use:

```text
curl -fsSL https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.sh | sh
irm https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.ps1 | iex
```

Both do the same steps, in this order, and stop at the first failure:

1. Detect the platform: `linux`/`macos`/`windows` and `x64`/`arm64` (a Rosetta shell on
   Apple silicon is `arm64`). No bundled build (another OS or CPU, musl libc) is an
   error that points to the plain JAR.
2. Resolve the install directory to one canonical spelling (absolute, without `.`,
   `..` or symbolic links in the part that exists), so that two spellings of one
   directory are one directory. Refuse it when it exists and is neither empty nor
   an earlier install (`lib/applogger.jar` is the marker), and refuse `/`, the home
   directory and similar. On Windows, an earlier install whose JAR or runtime image
   is held open is in use: stop here, before anything is downloaded.
3. Download `SHA256SUMS`: `<base>/latest/download/SHA256SUMS`, or
   `<base>/download/v<version>/SHA256SUMS` for a pinned version. `<base>` defaults to
   `https://github.com/YarlisAISolutions/app-logger/releases`; it may be another
   `https` URL, a `file://` URL or a local directory with the same layout. The line
   whose name is `applogger-<version>-<os>-<arch>.tar.gz` (`.zip` on Windows) gives
   the version and the expected checksum. The name must be a release file name
   (the version part matches `N.N.N` with an optional suffix) and the checksum 64
   hex digits; anything else is an error. This is how "latest" is resolved: no API
   call and no redirect parsing.
4. Download `<base>/download/v<version>/<archive>` and compare its SHA-256. A
   mismatch is an error. With `--archive FILE` / `-Archive FILE` steps 3 and 4 are
   replaced by that file, checked against `FILE.sha256` when it exists (a warning
   says so when it does not).
5. Unpack into a staging directory **next to** the install directory, and run
   `bin/applogger version` from there. If it does not run, nothing is replaced.
6. Put it in place: an earlier install is moved aside, the new one renamed into
   place, the old one deleted. A `conf/applogger.conf` in the old install directory
   is carried over. Every directory move is a rename (`install.ps1` uses
   `Directory.Move`, never `Move-Item`, which would copy and delete file by file
   when a rename is refused). If the installer stops between the two moves (a
   failed move, Ctrl+C, a hang-up), the old install is put back; if that is not
   possible it is kept where it was moved to and the message says where.
7. Make the command available. `install.sh` links `<bin-dir>/applogger` to the
   launcher. It replaces only a link that points to an App Logger launcher (an
   earlier install); a file, or a link to anything else, is left alone with a
   warning. `install.ps1` appends `<install-dir>\bin` to the **user** `PATH` in the
   registry, once, preserving the existing value and its type, and updates the
   current session; if the registry value cannot be read or written it warns and
   names the folder to add, because the install itself is done.

   When `<bin-dir>` is not on `PATH`, `install.sh` adds it for new terminals by
   appending two lines, a comment `# Added by the App Logger installer (…)` and
   `export PATH="<bin-dir>:$PATH"`, to the start-up file of the user's shell
   (`$SHELL`): `~/.zshrc` (`$ZDOTDIR` honoured) for zsh; for bash `~/.bashrc`, and
   on macOS, where terminals start login shells, the file bash itself reads: the
   first that exists of `~/.bash_profile`, `~/.bash_login` and `~/.profile`, or a
   new `~/.bash_profile` when none exists (never a new `~/.bash_profile` next to an
   existing `~/.bash_login`, which bash would then stop reading); `~/.profile` for
   any other shell. For fish it writes
   `~/.config/fish/conf.d/applogger.fish` (`$XDG_CONFIG_HOME` honoured) with the
   fish syntax. A `<bin-dir>` below the home directory is written as `$HOME/…`. The
   line is added once: a file that already has it is left as it is. `PATH` is the
   only variable involved; nothing else (no `JAVA_HOME`) is needed. The start-up
   file is **not** touched, and the line to add is printed instead, when:
   `--no-path-update` or `APPLOGGER_NO_PATH_UPDATE` is set (`0`, `false`, `no` and
   `off` mean "do update"); `<bin-dir>` is already on `PATH`; it runs as root under
   `sudo` (`SUDO_USER` set: the home directory may be another user's); the directory
   name has a character outside `A-Z a-z 0-9 _ . / space + @ % , = -` (only plain
   text is ever written into a shell file); or the file cannot be written. The
   printed line is for the same file the installer would have changed. A script
   cannot change the environment of the terminal that started it, so the installer
   also prints the command for the current terminal, and uses the full path in the
   next steps it prints.
8. Print numbered next steps: `applogger setup`, an ad hoc `run`, `skill install`.
   With `--setup` / `-Setup` it starts `applogger setup` on the terminal.

| | `install.sh` | `install.ps1` | Environment |
|---|---|---|---|
| Version | `--version X.Y.Z` | `-Version X.Y.Z` | `APPLOGGER_VERSION` |
| Install directory | `--dir DIR` (default `~/.local/share/applogger`) | `-InstallDir DIR` (default `%LOCALAPPDATA%\Programs\AppLogger`) | `APPLOGGER_INSTALL_DIR` |
| Command link directory | `--bin-dir DIR` (default `~/.local/bin`) | — | `APPLOGGER_BIN_DIR` |
| Leave `PATH` alone | `--no-path-update` | `-NoPathUpdate` | `APPLOGGER_NO_PATH_UPDATE` |
| Mirror | `--base-url URL` | `-BaseUrl URL` | `APPLOGGER_BASE_URL` |
| Offline archive | `--archive FILE` | `-Archive FILE` | — |
| Guided setup afterwards | `--setup` | `-Setup` | — |
| Errors only | `--quiet` | `-Quiet` | — |

Rules: no administrator rights are needed or requested; nothing outside the install
directory, the command link and the one `PATH` entry (a line in the shell start-up
file; on Windows the user `PATH`) is changed; nothing is
executed from the download except `applogger version`; `install.sh` defines only
functions until its last line, so a truncated download runs nothing; `install.ps1`
runs inside one script block and leaves no variables in the session; both are plain
ASCII. The checksum protects against a damaged or substituted download, not against
a compromised release: `SHA256SUMS` comes from the same origin as the archive.
Transport: with curl, `install.sh` allows only HTTPS, also for redirects
(`--proto`, `--proto-redir`), and passes `--no-insecure`, so an `insecure` line in
`~/.curlrc` cannot switch certificate checks off; the rest of `~/.curlrc` (a proxy,
a CA bundle) still applies. With wget it relies on wget's own defaults, which do not
limit redirects to HTTPS; curl is used when both are present. `install.ps1` resolves
an install folder that is a junction or symbolic link to the folder it points to.
`APPLOGGER_DOWNLOADER=curl|wget` forces the download tool of `install.sh` (tests).

### Agent skill

`skills/app-logger/` is an Agent Skill (agentskills.io): `SKILL.md` with YAML front
matter (`name: app-logger`, equal to the folder name; `description` of at most 1024
characters that says what it does and when to use it) and `references/*.md`, one
level deep, each linked from `SKILL.md`, which stays under 500 lines. It describes
only behaviour that this specification defines, and names only commands that exist.

`applogger skill` installs the copy bundled in the JAR (§10):

```text
applogger skill list
applogger skill install   [--agent NAME[,NAME…]] [--scope user|project] [--dir DIR] [--force] [--dry-run]
applogger skill uninstall [--agent NAME[,NAME…]] [--scope user|project] [--dir DIR] [--dry-run]
applogger skill show
```

| `--agent` | User scope (below the home directory) | Project scope (below the current directory) | Found when the home directory has |
|---|---|---|---|
| `claude` | `.claude/skills` | `.claude/skills` | `.claude` |
| `codex` | `.agents/skills` | `.agents/skills` | `.codex` |
| `cursor` | `.cursor/skills` | `.cursor/skills` | `.cursor` |
| `gemini` | `.gemini/skills` | `.gemini/skills` | `.gemini` |
| `copilot` | `.copilot/skills` | `.github/skills` | `.copilot` |
| `agents` | `.agents/skills` | `.agents/skills` | — |

- The skill is written to `<skills directory>/app-logger/`. `--scope` defaults to
  `user`. `--dir DIR` names a skills directory directly (`~` allowed) and excludes
  `--agent` and `--scope`.
- `--agent` may be repeated or comma-separated. `all` is every row. `auto` (the
  default) is `claude` when Claude Code is found, plus `agents` when Codex, Cursor,
  Gemini CLI or GitHub Copilot is found (they all read the shared directory); when
  nothing is found it is `agents`, and the output says so. Each directory is written
  once.
- `install` updates an existing copy (a folder whose `SKILL.md` front matter says
  `name: app-logger`) and accepts an empty folder. A non-empty folder that is not
  the skill is refused unless `--force`; a file of that name is always refused.
  The skill folder itself may be a symbolic link (some tools link an agent's folder
  to a shared copy) and is followed; a symbolic link anywhere below it, a folder or
  a file, is refused, so nothing outside the skill folder is ever written. All
  targets are checked before anything is written, including that the nearest
  existing parent of each is a writable directory; the list of what was installed
  is printed after the writes.
- `uninstall` deletes only the files the bundled skill consists of, `SKILL.md` last
  (it is what marks the folder as the skill, so a removal that stopped halfway can
  be run again), then the folders that became empty. Other files stay. A folder that
  is not the skill, or that has a symbolic link below it, is left untouched and the
  exit code is 1.
- The home directory is `$HOME` when it is set to an absolute path (outside
  Windows), otherwise Java's `user.home`: that is where the agents look.
- `list` prints, per agent, whether it was found, whether the skill is installed
  (for every agent except Claude Code the shared directory counts) and the user-scope
  directory. `show` prints `SKILL.md`.
- Exit codes: `0` success, `1` refused or I/O failure, `2` usage error.

`.claude-plugin/plugin.json` and `.claude-plugin/marketplace.json` make the
repository a Claude Code plugin (name `app-logger`, source `./`, skills from
`skills/`). `plugin.json` carries the version of the `VERSION` file.
