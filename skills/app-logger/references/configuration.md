# applogger.conf reference

## Syntax

- UTF-8 text, at most 1 MB. `[section]` headers and `key = value` lines.
- A line whose first non-blank character is `#` or `;` is a comment. There are
  **no inline comments**: a `#` inside a value is part of the value.
- The value is everything after the first `=`, trimmed. Backslashes are literal.
  No quotes, no escapes, no line continuation. An empty value means "not set".
- `${NAME}` expands an environment variable (or Java system property);
  `${NAME:-fallback}` supplies a default; `$$` is a literal `$`. An unset variable
  without a fallback is an error.
- `~/` at the start of `path` and of `[log] file` means the user's home directory.
- Unknown sections or keys and duplicates are errors, reported with the line number.
- Relative `path` values resolve against the config file's directory.

## Keys

| Section | Key | Default | Meaning |
|---|---|---|---|
| `server` | `host` | `127.0.0.1` | Bind address. `0.0.0.0` or `::` for all interfaces (needs a token). |
| | `port` | `8765` | TCP port, 0–65535. |
| | `token` | not set | Shared secret, 8–256 printable ASCII characters without spaces. |
| | `allow-anonymous` | `false` | Must be `true` to bind a non-loopback host without a token. Avoid. |
| | `dashboard` | `true` | Serve the web UI at `/`. |
| | `cors-origin` | not set | Sent as `Access-Control-Allow-Origin`. Requires `token`. |
| `defaults` | `lines` | `200` | Last N lines per file, 1–10000. |
| | `interval` | `2m` | Scan period, `200ms`–`24h`. |
| | `charset` | `UTF-8` | Any charset the JVM supports. |
| | `max-line-length` | `8192` | Longer lines are cut and end with `…`. 64–1048576. |
| | `max-scan-bytes` | `16MB` | Most bytes read from the end of one file per scan. `4KB`–`1GB`. |
| | `match` | `newest` | For globs: `newest` match only, or `all`. |
| | `max-files` | `10` | With `match = all`: the newest N matches, 1–50. |
| | `follow-symlinks` | `false` | Tail a file that is a symbolic link. |
| `log` | `level` | `info` | App Logger's own log: `debug`, `info`, `warn`, `error`. |
| | `file` | not set | Also write its own log here (stderr otherwise). |
| | `max-size` | `5MB` | Rotate its own log above this size. |
| | `keep` | `3` | Rotated files kept, 0–20. |
| `source:<name>` | `path` | **required** | A file or a glob (`*`, `?`, `**`, `[a-z]`, `{a,b}`). Both `/` and `\` work as separators. |
| | `label` | the name | Display name. |
| | `include` | not set | Keep only lines where this regex finds a match. |
| | `exclude` | not set | Drop lines where this regex finds a match (after `include`). |
| | `lines`, `interval`, `charset`, `max-line-length`, `max-scan-bytes`, `match`, `max-files`, `follow-symlinks` | from `[defaults]` | Per-source override. |

- Source names: `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`, case-sensitive, 1 to 100 sources.
- Durations: a number with `ms`, `s`, `m`, `h` or `d`; a bare number is seconds.
- Sizes: bytes, or with `B`, `KB`, `MB`, `GB`.
- Booleans: `true/false`, `yes/no`, `on/off`, `1/0`.

## Full example

```ini
[server]
host = 127.0.0.1
port = 8765

[defaults]
lines = 200
interval = 2m

[log]
level = info
file = ~/applogger.log

[source:tomcat]
label = Tomcat (catalina)
path = C:\Program Files\Apache\Tomcat 10\logs\catalina.*.log
lines = 500
interval = 1m
include = ERROR|WARN|Exception
exclude = HealthCheck

[source:nginx]
path = /var/log/nginx/*.log
match = all
max-files = 3
```

## Where App Logger looks for the config

First that exists:

1. `--config <file>`
2. the `APPLOGGER_CONFIG` environment variable
3. `./applogger.conf`
4. the user config directory
5. the system config directory
6. `<install dir>/conf/applogger.conf`

| OS | User config directory | System config directory |
|---|---|---|
| Linux | `~/.config/applogger/` (or `$XDG_CONFIG_HOME/applogger/`) | `/etc/applogger/` |
| macOS | `~/Library/Application Support/AppLogger/` | `/Library/Application Support/AppLogger/` |
| Windows | `%APPDATA%\AppLogger\` | `%ProgramData%\AppLogger\` |

A system-scope service never reads `./applogger.conf` or the user directory.

## Commands that help

```sh
applogger init  --config applogger.conf   # write an annotated example (refuses to overwrite)
applogger check --config applogger.conf   # validate and show which files each source resolves to
```

`init` and the setup wizard write the file readable by its owner only, because it
can hold the token.
