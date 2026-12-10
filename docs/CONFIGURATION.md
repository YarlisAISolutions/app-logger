# Configuration reference

This is the complete reference for `applogger.conf`. For a quick overview, see the
[Configuration section of the README](../README.md#configuration).

Validate a file at any time:

```sh
applogger check --config /path/to/applogger.conf
```

`check` parses the file, reports every problem at once with its line number, resolves
every source path and prints the files it found. It exits `0` when the file is valid
and `2` when it is not.

## Contents

- [File format](#file-format)
- [Where App Logger looks for the file](#where-app-logger-looks-for-the-file)
- [Sections and keys](#sections-and-keys)
- [Value types](#value-types)
- [Variables and home directory](#variables-and-home-directory)
- [Paths and globs](#paths-and-globs)
- [Symbolic links](#symbolic-links)
- [Filters: include and exclude](#filters-include-and-exclude)
- [Writing safe patterns](#writing-safe-patterns)
- [Character sets](#character-sets)
- [Limits](#limits)
- [Error messages](#error-messages)
- [Recipes](#recipes)

## File format

`applogger.conf` is an INI-like text file read by App Logger's own parser.

| Rule | Detail |
|---|---|
| Encoding | UTF-8. A leading byte-order mark is ignored. Invalid UTF-8 is an error. Files larger than 1 MB are rejected. |
| Line endings | `\n` or `\r\n`. |
| Comments | A line whose first non-blank character is `#` or `;`. |
| No inline comments | `#` or `;` after a value is part of the value. |
| Sections | `[server]`, `[defaults]`, `[log]` and any number of `[source:<name>]`. Section names are case-insensitive; the source name is case-sensitive. Each fixed section may appear once. |
| Entries | `key = value`, split at the **first** `=`. Key and value are trimmed. Keys are case-insensitive. |
| Values | Literal. No quotes, no escapes, no line continuation. Backslashes stay backslashes. |
| Empty value | `key =` means "not set": the default applies. |
| Strictness | Unknown sections, unknown keys, duplicate keys in one section, duplicate sections and duplicate source names are errors. |

### Why not `.properties`?

Java's `java.util.Properties` format treats `\` as an escape character. `C:\new\logs`
would contain a newline, and `C:\Program Files` would silently lose its backslash.
YAML would need a library and JSON would need every backslash doubled. The INI-like
format is small, has no escapes, and keeps Windows paths exactly as Explorer shows them:

```ini
[source:orders]
path = C:\Program Files\Acme Orders\logs\orders.log
```

## Where App Logger looks for the file

`run`, `check`, `tail`, `service install` and `service print` use the first file found:

| # | Location |
|---|---|
| 1 | `--config FILE` |
| 2 | The `APPLOGGER_CONFIG` environment variable |
| 3 | `applogger.conf` in the current working directory |
| 4 | `applogger.conf` in the user configuration directory |
| 5 | `applogger.conf` in the system configuration directory |
| 6 | `<install>/conf/applogger.conf`, when running from a release archive |

| OS | User configuration directory | System configuration directory |
|---|---|---|
| Linux and others | `$XDG_CONFIG_HOME/applogger`, default `~/.config/applogger` | `/etc/applogger` |
| macOS | `~/Library/Application Support/AppLogger` | `/Library/Application Support/AppLogger` |
| Windows | `%APPDATA%\AppLogger` | `%ProgramData%\AppLogger` |

A file named by `--config` or `APPLOGGER_CONFIG` is used even if it does not exist, so
you get a clear error instead of a different file. Both accept a leading `~` for your
home directory.

`service` commands for **system scope** use only steps 1, 2, 5 and 6: never
`./applogger.conf` or your user configuration directory, because the service runs as
root or LocalSystem. On Linux and macOS that file (and every directory above it) must
also be owned by root and not writable by others; see
[SERVICES.md](SERVICES.md#before-you-install).
When nothing is found, the error lists every place it looked:

```text
applogger: no configuration file found. Looked for:
  /home/you/applogger.conf
  /home/you/.config/applogger/applogger.conf
  /etc/applogger/applogger.conf
  /opt/applogger/conf/applogger.conf
Create one with 'applogger setup' or 'applogger init', or pass --config FILE.
Run 'applogger help' for usage.
```

Release archives ship `conf/applogger.conf.example`. It is not read until you copy it
to `conf/applogger.conf`.

Two commands create a file for you:

- `applogger setup` asks questions and writes a minimal file (default: the user
  configuration directory; the system configuration directory when run as root or
  from an elevated prompt).
- `applogger init [--config FILE] [--force]` writes the fully annotated example
  (default: `./applogger.conf`).

On Linux and macOS both write the file with mode `600` (owner only) and refuse to write
through a symbolic link:

```text
$ applogger init --config lnk.conf --force
applogger: IOException: refusing to write through a symbolic link: /srv/app/lnk.conf
```

On Windows the file inherits the permissions of its folder; restrict it yourself if it
holds a token (`icacls <file> /inheritance:r /grant:r Administrators:F SYSTEM:F`, plus
the account that runs App Logger).

## Sections and keys

### `[server]`

| Key | Type | Default | Allowed | Meaning |
|---|---|---|---|---|
| `host` | string | `127.0.0.1` | no whitespace | Address to listen on. `127.0.0.1` or `::1`: this machine only. `0.0.0.0` or `::`: every interface. A host name is resolved at start. |
| `port` | integer | `8765` | 0–65535 | TCP port. `0` lets the operating system choose a free port (useful in tests). |
| `token` | string | unset | 8–256 printable ASCII characters (`!` to `~`), no spaces | Shared secret. When set, every API route except `/api/v1/health` requires it in the `Authorization: Bearer` or `X-AppLogger-Token` header. Without a token, requests that come through a proxy are rejected. |
| `allow-anonymous` | boolean | `false` | | Must be `true` to listen on a non-loopback `host` without a `token`. App Logger then logs a warning at start. |
| `dashboard` | boolean | `true` | | Serve the web dashboard at `/`. When `false`, `/`, `/index.html` and every `/assets/…` return 404; the API is unaffected. |
| `cors-origin` | string | unset | requires `token` | When set, every response carries `Access-Control-Allow-Origin: <value>` and `Vary: Origin`, and `OPTIONS` preflight requests are answered with 204. Use it when another web application calls the API from a browser. Without a token any website could read the logs through a visitor's browser, so a token is required. |

```ini
[server]
host = 0.0.0.0
port = 8765
token = ${APPLOGGER_TOKEN}
cors-origin = https://ops.example.com
```

`check` summarises who can connect on its `Server:` line:

| Configuration | `Server:` line |
|---|---|
| loopback, no token | `http://127.0.0.1:8765/  (no token, this machine only)` |
| token | `http://0.0.0.0:8765/  (token required)` |
| token and `cors-origin` | `http://0.0.0.0:8765/  (token required, browsers on https://ops.example.com may call the API)` |
| non-loopback, `allow-anonymous = true` | `http://0.0.0.0:8765/  (no token, ANONYMOUS ACCESS)` |

The **bind guard**: a non-loopback `host` with no `token` and `allow-anonymous = false`
is refused by `check` (exit 2) and by `run`:

```text
applogger: refusing to listen on 0.0.0.0 without a token: set [server] token (8+ characters), bind to 127.0.0.1, or set allow-anonymous = true
```

### `[defaults]`

Values every source inherits. Each key can be overridden in a `[source:<name>]` section.

| Key | Type | Default | Allowed | Meaning |
|---|---|---|---|---|
| `lines` | integer | `200` | 1–10000 | How many of the last lines to keep per file, counted after `include`/`exclude`. |
| `interval` | duration | `2m` | 200ms–24h | Delay between the end of one scan and the start of the next. The first scan runs immediately at start. |
| `charset` | charset name | `UTF-8` | any charset the Java runtime supports | Encoding of the log file. See [Character sets](#character-sets). |
| `max-line-length` | integer | `8192` | 64–1048576 | Maximum characters per line. Longer lines are cut and end with `…` (the ellipsis counts towards the limit). |
| `max-scan-bytes` | size | `16MB` | 4KB–1GB | Maximum bytes read backwards from the end of one file per scan. |
| `match` | `newest` or `all` | `newest` | | For a glob: tail only the most recently modified match, or several matches. |
| `max-files` | integer | `10` | 1–50 | With `match = all`: tail the newest *N* matches, newest first. |
| `follow-symlinks` | boolean | `false` | | Read a log file that is a symbolic link. See [Symbolic links](#symbolic-links). |

### `[log]`

App Logger's own diagnostic log, not the logs it tails. It always goes to stderr;
`file` adds a file.

| Key | Type | Default | Allowed | Meaning |
|---|---|---|---|---|
| `level` | `debug`, `info`, `warn`, `error` | `info` | | Minimum level written. `debug` logs every scan. |
| `file` | path | unset | | Also append to this file. `~` and relative paths are expanded as for `path`. |
| `max-size` | size | `5MB` | at least 1KB | Rotate the file when it grows past this size. |
| `keep` | integer | `3` | 0–20 | Rotated files kept as `<file>.1` (newest) … `<file>.<keep>`. `0` deletes the file on rotation instead of keeping a copy. |

The command-line option `run --log-file FILE` takes precedence over `[log] file`. If
rotation fails (on Windows another program may hold the file open), App Logger keeps
writing to the current file and retries a minute later.
Background services on macOS and Windows write their own log file (see
[SERVICES.md](SERVICES.md#where-the-logs-go)); on Linux they log to the journal.

A log line looks like this:

```text
2026-12-10T00:43:04.733Z INFO  App Logger 0.1.0 listening on http://127.0.0.1:8765
```

### `[source:<name>]`

One section per log. The name appears in API URLs (`/api/v1/sources/<name>`) and in
the dashboard address (`#<name>`).

| Key | Type | Default | Meaning |
|---|---|---|---|
| `path` | path or glob | **required** | The file(s) to tail. See [Paths and globs](#paths-and-globs). |
| `label` | string | the source name | Display name. |
| `include` | Java regex | unset | Keep only lines where the regex finds a match. |
| `exclude` | Java regex | unset | Drop lines where the regex finds a match. Applied after `include`. |
| `lines`, `interval`, `charset`, `max-line-length`, `max-scan-bytes`, `match`, `max-files`, `follow-symlinks` | | from `[defaults]` | Per-source overrides. |

Source names are 1–64 characters from `A-Z a-z 0-9 . _ -`, start with a letter or
digit, and must not contain `..`. Names are case-sensitive: `App` and `app` are
different sources. A configuration has at least 1 and at most 100 sources.

## Value types

| Type | Syntax | Valid examples | Invalid |
|---|---|---|---|
| Integer | optional sign and up to 10 digits | `200`, `+5` | `1e3`, `1,000` |
| Duration | whole number, optional space, unit `ms`, `s`, `m`, `h`, `d` (any case). No unit means seconds. | `500ms`, `30s`, `90 s`, `2m`, `1h`, `1d`, `45` | `1.5m`, `2 minutes` |
| Size | whole number, optional space, unit `B`, `KB`, `MB`, `GB` (powers of 1024, any case). No unit means bytes. | `4096`, `64KB`, `16mb`, `1GB` | `1.5MB`, `16M` |
| Boolean | `true`/`false`, `yes`/`no`, `on`/`off`, `1`/`0`, any case | `true`, `Off` | `maybe` |
| Charset | a name or alias known to Java | `UTF-8`, `UTF-16LE`, `windows-1252`, `ISO-8859-1`, `Shift_JIS` | `UTF-99` |
| Regex | `java.util.regex.Pattern` syntax | `ERROR\|WARN`, `(?i)timeout` | `([` |

## Variables and home directory

Values may refer to environment variables and Java system properties:

| Syntax | Result |
|---|---|
| `${NAME}` | Environment variable `NAME`; if unset, Java system property `NAME`; if both are unset, a configuration error. |
| `${NAME:-fallback}` | As above, but `fallback` when `NAME` is unset **or empty**. The fallback may be empty: `${APPLOGGER_TOKEN:-}`. |
| `$$` | A literal `$`. |
| `$` followed by anything else | Kept as is: `$HOME` stays `$HOME`. |

Variable names may contain `A-Z a-z 0-9 _ . -`. Expansion applies to values only.

```ini
[server]
token = ${APPLOGGER_TOKEN}

[source:tomcat]
path = ${CATALINA_BASE:-/opt/tomcat}/logs/catalina.*.log

[source:billing]
# a file literally named "cost$1.log"
path = /var/log/billing/cost$$1.log
```

Variables are read from the environment of the App Logger process. A background
service does **not** see the variables of your interactive shell. Either set them in the
service's environment, or write the value into the file.

In `path` and `[log] file` only, a leading `~/` or `~\`, or a value of exactly `~`, is
replaced by the home directory of the user running App Logger.

## Paths and globs

### Literal paths

A `path` without any of `* ? [ {` is a literal file.

- Absolute paths are used as they are: `/var/log/app.log`, `C:\logs\app.log`.
- Relative paths are relative to **the directory of the configuration file**, not the
  working directory. (In ad-hoc mode, `run --file`, they are relative to the working
  directory.)
- If the path names a directory, the source reports `error: not a regular file: …`.
- If the path is a symbolic link, the source reports an error unless
  `follow-symlinks = true` (see below).
- If nothing exists at the path, the source reports `missing` and is checked again on
  every scan.

### Globs

A `path` containing `*`, `?`, `[` or `{` is a glob. App Logger uses its own glob
matcher so that patterns behave the same on every OS.

| Pattern | Meaning |
|---|---|
| `*` | Any run of characters within one path segment. |
| `?` | Exactly one character, not a separator. |
| `**` | Any number of path segments, including none. `a/**/b` matches `a/b`, `a/x/b` and `a/x/y/b`. |
| `[abc]` | One of the listed characters. |
| `[a-z]` | One character in the range. |
| `[!a]` or `[^a]` | One character not listed. |
| `{a,b,c}` | Any of the alternatives. Alternatives may contain other glob syntax and may nest. |

How a glob is evaluated:

1. Both `/` and `\` are separators on every OS.
2. The part before the segment that holds the first glob character is the **base
   directory**. `/var/log/nginx/**/access*.log` has base `/var/log/nginx`.
3. The base directory is walked at most 8 levels deep. The base directory itself may
   be, or pass through, a symbolic link. Below it, symlinked directories are never
   entered, and symlinks to files are skipped unless `follow-symlinks = true`.
   Unreadable directories are skipped. A walk stops after 100,000 entries.
4. Matching is case-insensitive on Windows and case-sensitive on Linux and macOS.
5. Only regular files match.
6. `match = newest` keeps the match with the latest modification time (ties: the
   lexicographically greatest path). `match = all` keeps the `max-files` newest
   matches, newest first. A match whose modification time cannot be read (for example
   permission denied) ranks oldest; it never hides the readable matches.

Examples, with these files:

```text
/var/log/nginx/access.log          (modified 1 Dec)
/var/log/nginx/error.log           (modified 9 Dec, 10:00)
/var/log/nginx/a/b/access-1.log    (modified 9 Dec, 09:00)
```

| `path` | `match` | Result |
|---|---|---|
| `/var/log/nginx/**/access*.log` | `newest` | `a/b/access-1.log` |
| `/var/log/nginx/**/access*.log` | `all` | `a/b/access-1.log`, then `access.log` |
| `/var/log/nginx/{access,error}.log` | `newest` | `error.log` |
| `/var/log/nginx/[ae]*.log` | `newest` | `error.log` |
| `/var/log/NGINX/*.log` | `newest` | nothing on Linux (`missing`); `error.log` on Windows |

A `[` without a closing `]` is treated as a literal `[`. There is no escape character,
so a real file name containing `*`, `?` or `{` cannot be addressed literally; match it
with `?` instead.

Rotation needs no configuration: every scan re-resolves the glob and opens the file
again, so a new `catalina.2026-12-10.log` is picked up on the first scan after it
appears.

## Symbolic links

`follow-symlinks` (default `false`, in `[defaults]` or per source) decides whether App
Logger reads a log file that is a symbolic link.

**Why it is off.** Whoever can write to a tailed directory decides which names exist
in it. If App Logger followed links, that person could replace `app.log` with a link
to any file App Logger's account can read, for example `/etc/shadow` when a system
service runs as root, and the next scan would serve it over HTTP.

With `follow-symlinks = false`:

- a literal `path` whose last component is a link makes the source an `error`:
  ```text
  /var/log/app/link.log is a symbolic link; set follow-symlinks = true for this source if you trust it
  ```
- glob matches that are links are skipped;
- the file is opened without following links and checked again after opening, so a
  link swapped in between two steps is refused too.

Directories above the file (for example `/srv/app/current/logs/app.log` where
`current` is a link) and a glob's base directory may be links either way.

Turn it on per source only for links you control, such as a `current.log` that your
application points at the active file:

```ini
[source:current]
path = /var/log/app/current.log
follow-symlinks = true
```

`applogger check` lists the sources that follow links:

```text
follow-symlinks = true (symbolic links are tailed) for: current
```

## Filters: include and exclude

`include` and `exclude` are Java regular expressions searched anywhere in the line
(`Matcher.find()`, not a full match).

1. A line is kept only if `include` finds a match (when set).
2. A kept line is then dropped if `exclude` finds a match (when set).
3. Filters run during the backwards read, so `lines = 100` with `include = ERROR`
   means "the last 100 lines containing ERROR". App Logger keeps reading until it has
   100 matches, reaches the start of the file, or has read `max-scan-bytes`.
4. Filters see each line after it was cut to `max-line-length`.
5. Filters work on single lines. A stack trace's `at …` lines are dropped unless they
   match too.

Useful patterns:

| Goal | Value |
|---|---|
| Errors and warnings | `include = ERROR\|WARN` |
| Case-insensitive | `include = (?i)error\|timeout` |
| Java exceptions and their causes | `include = Exception\|Caused by:` |
| HTTP 5xx in an access log | `include = " 5\d\d ` |
| Hide health checks | `exclude = /health\|/ready` |

The dashboard filter and the API's `q` parameter are different: they are plain,
case-insensitive substrings applied to the lines already in the snapshot.

## Writing safe patterns

`include` and `exclude` run on log text that anyone who can write to the log controls.
Some patterns make Java's regex engine backtrack for a very long time on a long line.
To keep a bad pattern from burning the CPU, matching gets **2 seconds per file per
scan**. When the budget is used up, the source becomes an `error`:

```text
include/exclude took too long on a line; simplify the pattern (avoid several .* and nested repetition)
```

Write patterns that fail fast:

| Instead of | Write | Why |
|---|---|---|
| `ERROR.*Exception.*at .*timeout` | `^ERROR\b.*\btimeout` or two sources | Several `.*` in one pattern try every split of the line. |
| `(a+)+`, `(\w+\s?)*$` | `a+`, `[\w\s]*$` | Nested repetition can match the same text in exponentially many ways. |
| `.*ERROR.*` | `ERROR` | `find()` already searches anywhere; leading and trailing `.*` only add work. |
| `(ERROR\|WARN).*` | `\b(ERROR\|WARN)\b` | Word boundaries are cheap and precise. |
| `^.*\[main\].*$` | `\[main\]` | Anchors plus `.*` on both sides scan the line twice. |

Measured with App Logger 0.1.0 on one 20,000-character line: `ERROR.*Exception.*at .*timeout`
used up the 2 s budget (`applogger tail` exited with the message above); `^ERROR\b.*\btimeout`
finished at once.


## Character sets

`charset` tells App Logger how the file is encoded. Any charset of the Java runtime is
accepted; the bundled runtime includes the extended set (`jdk.charsets`), so legacy
code pages such as `windows-1252`, `Shift_JIS` or `GBK` work.

| Charset family | How it is read |
|---|---|
| UTF-8, ISO-8859-x, windows-125x, US-ASCII and other charsets where `\n` is one byte | Fast path: backwards in 64 KiB chunks, split on the `\n` byte, each line decoded on its own. A UTF-8 byte-order mark at the start is removed. |
| `UTF-16LE`, `UTF-16BE`, `UTF-32*` | Slow path: a window at the end of the file is decoded, then split. It starts at 256 KiB and grows four-fold only while more lines are needed, up to `min(file size, max-scan-bytes, 64 MB)`. |
| `UTF-16` (no byte order given) | Reads the byte-order mark: `FF FE` means little-endian, anything else big-endian. A file that holds only a byte-order mark has no lines. |

Malformed bytes are replaced with U+FFFD; reading never fails because of encoding.
A wrong `charset` does not cause an error either, it produces wrong text. A UTF-16 file
read as UTF-8 looks like this:

```text
l i n e   o n e
```

Each "space" is a NUL byte. Set `charset = UTF-16LE` to fix it.

## Limits

| Limit | Value | Configurable |
|---|---|---|
| Lines per file | 1–10,000 | `lines` |
| Characters per line | 64–1,048,576 | `max-line-length` |
| Bytes read per file per scan | 4 KB–1 GB | `max-scan-bytes` |
| Files per source | 1–50 | `max-files` |
| Sources | 1–100 | no |
| Scan interval | 200 ms–24 h | `interval` |
| Glob walk depth | 8 levels | no |
| Glob walk size | 100,000 entries | no |
| Config file size | 1 MB | no |
| Read chunk | 64 KiB | no |
| UTF-16/UTF-32 decode window | up to 64 MB | via `max-scan-bytes` |
| Time per scan | 30 s, then `scan timed out after 30 s (blocked reading <path>)` | no |
| `include`/`exclude` matching | 2 s per file per scan | no |
| Token length | 8–256 characters | no |

**Memory.** Snapshots are kept in memory. The worst case is roughly
sources × files per source × `lines` × `max-line-length` characters (Java stores most
text at one or two bytes per character). The launchers and services start the JVM with
a 256 MB heap; for big settings raise it with `APPLOGGER_JAVA_OPTS=-Xmx512m`
(foreground launchers) or lower `lines` and `max-line-length`. If the heap runs out,
the source reports `out of memory while reading; lower 'lines' or 'max-scan-bytes', or
raise the JVM heap`.

When `max-scan-bytes` is reached before `lines` lines were found, the oldest partial
line is discarded and the file is flagged `truncated: true` in the API. The dashboard
shows "Scan limit reached…" and `applogger tail` prints
`fewer lines than requested within max-scan-bytes` on stderr.

## Error messages

All problems in a file are reported together, sorted by line, and `check`/`run` exit
with code `2`. These are real messages from App Logger 0.1.0:

```text
applogger: configuration error
  /etc/applogger/bad.conf:3: port: 70000 is out of range (0 to 65535)
  /etc/applogger/bad.conf:4: token: must be 8 to 256 characters long
  /etc/applogger/bad.conf:5: allow-anonymous: 'maybe' is not a boolean (use true or false)
  /etc/applogger/bad.conf:6: unknown key 'colour' in [server]
  /etc/applogger/bad.conf:9: lines: 0 is out of range (1 to 10000)
  /etc/applogger/bad.conf:10: interval: '100ms' is out of range (200ms to 24h)
  /etc/applogger/bad.conf:11: charset: 'UTF-99' is not supported by this Java runtime
  /etc/applogger/bad.conf:12: max-line-length: 10 is out of range (64 to 1048576)
  /etc/applogger/bad.conf:13: max-scan-bytes: '1KB' is out of range (at least 4.0 KB, at most 1.0 GB)
  /etc/applogger/bad.conf:14: match: must be 'newest' or 'all' (was 'first')
  /etc/applogger/bad.conf:15: max-files: 51 is out of range (1 to 50)
  /etc/applogger/bad.conf:18: level: 'verbose' must be debug, info, warn or error
  /etc/applogger/bad.conf:19: max-size: '10' is out of range (at least 1.0 KB)
  /etc/applogger/bad.conf:20: keep: 30 is out of range (0 to 20)
  /etc/applogger/bad.conf:22: invalid source name 'bad name' (1-64 characters: letters, digits, '.', '_' or '-', starting with a letter or digit)
  /etc/applogger/bad.conf:26: variable 'NOPE' is not set (set it, or write ${NOPE:-default})
  /etc/applogger/bad.conf:27: include: invalid regular expression: Unclosed character class
  /etc/applogger/bad.conf:29: duplicate key 'lines' in [source:app] (first set on line 28)
  /etc/applogger/bad.conf:31: duplicate source name 'app' (first defined on line 25)
  /etc/applogger/bad.conf:35: path: invalid glob '/var/log/{a,b.log': unclosed '{'
  /etc/applogger/bad.conf:37: [source:nopath] needs a 'path'
  /etc/applogger/bad.conf:40: unknown section [mystery] (expected [server], [defaults], [log] or [source:<name>])
  /etc/applogger/bad.conf:41: expected 'key = value' or '[section]' but found 'just text'
```

Other messages you may see:

| Message | Cause |
|---|---|
| `<file>: file not found` | `--config` or `APPLOGGER_CONFIG` names a file that does not exist. |
| `<file>: no sources configured; add at least one [source:<name>] section with a 'path'` | The file has no source sections. |
| `<file>: host 0.0.0.0 is reachable from other machines but no token is set; set [server] token or allow-anonymous = true` | The bind guard, reported by `check`. |
| `<file>: not valid UTF-8 text` | Save the file as UTF-8. |
| `'<key>' must be inside a section such as [server] or [source:<name>]` | A `key = value` line before the first section. |
| `duplicate section [server] (first defined on line N)` | `[server]`, `[defaults]` or `[log]` appears twice. |
| `too many sources (N); the maximum is 100` | More than 100 source sections. |
| `token: may only contain printable ASCII characters without spaces` | The token has a space, a control character or a non-ASCII character. |
| `cors-origin needs a token: without one any website could read the logs through the visitor's browser` | `cors-origin` is set but `token` is not. |

Ad-hoc options are validated the same way:

```text
$ applogger run --file /var/log/app.log --lines 0
applogger: configuration error
  config: --lines: 0 is out of range (1 to 10000)
```

## Recipes

Every recipe below passes `applogger check`. Paths that do not exist on your machine
show as `missing`, which is harmless.

### Tomcat (Linux and Windows)

```ini
[defaults]
lines = 500
interval = 1m

[source:tomcat]
label = Tomcat (catalina)
path = ${CATALINA_BASE:-/opt/tomcat}/logs/catalina.*.log
match = newest

[source:tomcat-errors]
label = Tomcat errors and warnings
path = ${CATALINA_BASE:-/opt/tomcat}/logs/catalina.*.log
match = newest
lines = 100
include = SEVERE|ERROR|WARNING|Exception
```

On Windows, write the path as Explorer shows it:

```ini
[source:tomcat]
path = C:\Program Files\Apache Software Foundation\Tomcat 10.1\logs\catalina.*.log
```

### Spring Boot

With `logging.file.name=/var/log/orders/orders.log`, Spring Boot writes the current
log to that file and rolls old ones into compressed archives next to it. Tail the
current file by name, so archives (`.gz`) are never matched:

```ini
[source:orders]
label = Orders service
path = /var/log/orders/orders.log
lines = 1000
interval = 30s

[source:orders-errors]
label = Orders: errors
path = /var/log/orders/orders.log
include = ERROR|Exception|Caused by:
lines = 200
```

### IIS on Windows

IIS writes one W3C log per site per day, such as `u_ex261209.log`:

```ini
[source:iis-default]
label = IIS Default Web Site
path = C:\inetpub\logs\LogFiles\W3SVC1\u_ex*.log
match = newest
lines = 300

[source:iis-5xx]
label = IIS server errors
path = C:\inetpub\logs\LogFiles\W3SVC1\u_ex*.log
include = \s5\d\d\s
exclude = /health
lines = 100
```

### nginx access log

```ini
[source:nginx-access]
label = nginx access
path = /var/log/nginx/access.log
lines = 500
interval = 15s

[source:nginx-5xx]
label = nginx 5xx and upstream timeouts
path = /var/log/nginx/access.log
include = " 5\d\d |upstream timed out
lines = 100
```

The leading `"` in the regex is part of the pattern: it matches the end of the quoted
request line before the status code.

### Rotated logs with the date in the name

For `app-2026-12-08.log`, `app-2026-12-09.log`, … use a glob and `match = newest`.
App Logger moves to the new file on the first scan after it is created:

```ini
[source:app]
path = /var/log/app/app-*.log
match = newest
```

If old files are compressed (`app-2026-12-08.log.gz`), the pattern above already
excludes them because it ends in `.log`.

### Many files at once

`match = all` tails several files, newest first. Each file gets its own `lines`, and
the dashboard shows one tab per file:

```ini
[source:workers]
label = Batch workers
path = /var/log/workers/worker-*.log
match = all
max-files = 5
lines = 100
```

The text route then separates the files like `tail` does:

```text
==> /var/log/workers/worker-3.log <==
worker-3 line 3
worker-3 line 4

==> /var/log/workers/worker-2.log <==
worker-2 line 3
worker-2 line 4
```

### Errors only

```ini
[source:errors]
label = Errors only
path = /var/log/myapp/app.log
include = \b(ERROR|FATAL)\b|Exception
exclude = HealthCheck
lines = 100
max-scan-bytes = 64MB
```

A larger `max-scan-bytes` lets App Logger look further back when errors are rare.

### UTF-16 output from PowerShell

Windows PowerShell 5.1 writes UTF-16LE with a byte-order mark when you redirect with
`>` or use `Out-File`:

```ini
[source:nightly-job]
label = Nightly job (PowerShell)
path = C:\Jobs\nightly\output.log
charset = UTF-16
```

Use `UTF-16` when the file starts with a byte-order mark and `UTF-16LE` when it does
not. For files written by older Windows programs in the ANSI code page, use
`charset = windows-1252`.

### Keep the token out of the file

```ini
[server]
host = 0.0.0.0
token = ${APPLOGGER_TOKEN}
```

Set `APPLOGGER_TOKEN` in the environment of the process that runs App Logger. For a
background service, that is the service's environment, not your shell's.
