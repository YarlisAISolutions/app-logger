# Changelog

All notable changes to App Logger are documented in this file.

The format follows Keep a Changelog, and the project uses Semantic Versioning.

## [Unreleased]

## [0.2.0] - 2026-12-18

### Added

- **`applogger start`, `stop` and `restart`.** Top-level shortcuts for
  `applogger service start|stop|restart`, with the same `--scope` and `--name`
  options, output and exit codes.

- **`applogger upgrade` (also `update`).** Looks up the newest release and installs
  it in place of the running one. On macOS and Linux an install from a release
  archive is replaced by the installer bundled in the JAR (download, SHA-256 check,
  trial run, swap; `conf/applogger.conf` and the command link are kept). On Windows
  and for a plain JAR it prints the exact steps. `--check` only reports, `--version`
  picks a release, `--base-url` or `APPLOGGER_BASE_URL` a mirror. App Logger still
  never checks for updates by itself.
- **Dashboard sidebar.** A search box for sources (from six sources on), status
  pills with counts that filter the list (All, OK, Missing, Error, Pending), pins
  that keep chosen sources at the top, arrow-key navigation between sources, a
  button that hides the sidebar, and a foldable "This server" panel. Pins and the
  folded states are remembered in the browser.

### Changed

- **npm publishing.** The Release workflow now publishes the npx launcher
  `@app-logger/app-logger` itself, with npm trusted publishing (no stored token) and
  provenance, after the GitHub Release exists.

- **Dashboard.** The GitHub link is no longer shown in the top bar. A source whose
  label equals its name shows it once, and each status explains itself on hover.

## [0.1.1] - 2026-12-16

The `npx` launcher under its new name, with a fix. App Logger's own code is unchanged; the
agent skill in the JAR names the new package.

### Added

- **Environment set-up from `npx`.** After the first install the launcher prints the
  `PATH`, `APPLOGGER_TOKEN` (freshly generated), `APPLOGGER_JAVA_OPTS` and
  `APPLOGGER_CONFIG` lines for the OS and shell (bash, zsh, fish, PowerShell,
  Command Prompt), filled in and ready to paste. It changes nothing by itself, and
  prints nothing when `CI` is set.

### Changed

- **npm package renamed to `@app-logger/app-logger`.** The unscoped name `app-logger`
  belongs to an unrelated package. Run App Logger with
  `npx @app-logger/app-logger <arguments>`. Version 0.1.0 is on npm under this name;
  it was published from the rename, so it also prints the environment set-up above.
  `@yarlisai/app-logger` 0.1.0 is the same launcher without it.

### Fixed

- **Token line of the `npx` environment set-up.** The launcher published as 0.1.0
  prints `APPLOGGER_TOKEN` as an active line. Pasted as it is, it makes every
  `applogger run` ask for the token, on the local machine too. The line is now
  commented out and says so. On Windows the suggested `Path` line no longer expands
  `%VAR%` entries already in the user `Path`.

## [0.1.0] - 2026-12-13

First public release.

### Added

- **One-line install.** `curl -fsSL …/install.sh | sh` on macOS and Linux and
  `irm …/install.ps1 | iex` on Windows pick the archive for the machine, verify its
  SHA-256 against the release's `SHA256SUMS`, check that it runs, install it without
  administrator rights, put the command on the `PATH` (the user `PATH` on Windows;
  one line in the shell start-up file on macOS and Linux when it is not there
  already) and print the next steps. Running it again upgrades in place.
  Options for a pinned version, other directories, a mirror, an offline archive and
  starting the guided setup right away.
- **Agent skill.** `skills/app-logger` is an Agent Skill (`SKILL.md` plus references)
  that teaches AI coding agents to install, configure, run and query App Logger.
  `applogger skill install` writes the copy bundled in the JAR for Claude Code,
  OpenAI Codex, Cursor, Gemini CLI, GitHub Copilot or the shared `.agents/skills`
  directory, per user or per project; `list`, `uninstall`, `show`, `--dry-run`. The
  repository is also a Claude Code plugin, and works with `gh skill install`,
  `npx skills add` and `gemini skills install`. `AGENTS.md` carries the project
  rules for coding agents that do not read `CLAUDE.md`.
- **Tailing.** Reads the last *N* lines of any text log file by reading backwards from
  the end in 64 KiB chunks, never the whole file. Bounded by `lines` (1–10000),
  `max-scan-bytes` (4KB–1GB, default 16MB) and `max-line-length` (64–1048576
  characters, longer lines cut with `…`).
- **Paths and globs.** Literal paths and App Logger's own cross-platform glob syntax
  (`*`, `?`, `**`, `[a-z]`, `[!a]`, `{a,b}`), with `match = newest` or `match = all`
  (`max-files` up to 50). Every scan re-resolves the path, so rotation and truncation
  need no configuration. Missing files are reported as `missing` and picked up when
  they appear. `follow-symlinks` (default `false`) controls whether a log file that is
  a symbolic link is read.
- **Filters.** Per-source `include` and `exclude` regular expressions applied during the
  backwards read.
- **Character sets.** Any charset of the Java runtime, including UTF-16 and UTF-32 with
  byte-order-mark detection, and legacy code pages such as `windows-1252`. Malformed
  input is replaced, never fatal. UTF-16/32 sources decode a window that grows only as
  needed.
- **Scheduling.** Each source scanned on its own `interval` (200ms–24h) into immutable
  snapshots; failures never stop the schedule, always turn the source into `error`,
  and are logged once per state change.
- **HTTP API.** `/api/v1/health`, `/api/v1/info`, `/api/v1/sources`,
  `/api/v1/sources/{name}` (JSON) and `/api/v1/sources/{name}/text`, with `lines`, `q`,
  `refresh` and `format` parameters.
- **Dashboard.** Built-in web UI with source list, status, filter with highlighting,
  line count, auto-refresh, scan now, follow, wrap, per-file tabs, copy, download,
  level colouring, dark and light themes, token prompt and keyboard shortcuts. No
  remote resources.
- **Security.** Loopback bind by default, optional token (Bearer or
  `X-AppLogger-Token`), bind guard for non-loopback addresses, `Host` header check
  against DNS rebinding, strict Content-Security-Policy, optional CORS origin.
- **Configuration.** INI-like `applogger.conf` with literal backslashes, `${VAR}` and
  `${VAR:-fallback}` expansion, `~` expansion, strict validation with line numbers, and
  a six-step lookup order.
- **CLI.** `setup` (interactive wizard), `init`, `run` (with ad-hoc `--file` mode),
  `check`, `tail`, `service`, `version`, `help`. Exit codes 0, 1 and 2.
- **Background services.** `applogger service install|uninstall|start|stop|restart|status|print`
  for systemd (user and system), launchd (agent and daemon), native Windows services
  hosted from pure Java through the Foreign Function & Memory API (Java 22+), and
  Windows Task Scheduler (user at logon, system at boot). `--name` for several
  instances, `--run-as USER[:GROUP]` for Linux and macOS system services, `--dry-run`,
  and `status` exit codes 0/3/4. On Windows, system scope, installing with the other
  mechanism (native service or Task Scheduler task) removes the earlier one first, so
  the same service is never registered twice.
- **npx launcher.** A new npm package in `npm/`, `@yarlisai/app-logger`, runs App Logger
  with `npx @yarlisai/app-logger <arguments>` on machines that already have Node.js 18
  or newer. It holds no Java: on first use it downloads the release archive for the
  machine, verifies its SHA-256 against the release's `SHA256SUMS`, unpacks it into the
  directory the one-line installers use (`~/.local/share/applogger`, Windows
  `%LOCALAPPDATA%\Programs\AppLogger`) and runs it; later runs reuse that install. A
  service installed through `npx` therefore never points into the npx cache. The
  package has no npm dependencies, and the Java build and tests still need only a JDK.
  Publishing the package to npm is a manual step (`npm/README.md`).
- **Start modes for the background service.** `applogger service install --start
  always|on-demand|scheduled` chooses when the service runs. `always` is the default:
  from boot or login, restarted if it stops. `on-demand` only registers it; it
  runs from `applogger service start` until it is stopped or the machine restarts.
  `scheduled` runs it inside `--window HH:MM-HH:MM` on `--days` (for example
  `--window 08:00-18:00 --days mon-fri`; `22:00-06:00` ends the next day) and lets it
  exit by itself when the window ends. The schedule uses a systemd timer, launchd
  `StartCalendarInterval` or a weekly Task Scheduler trigger. `install` and `--dry-run`
  print a `Starts:` line, and the setup wizard asks which mode you want.
- **`applogger run --window HH:MM-HH:MM [--days LIST]`** runs only inside that time of
  day, with or without a service. Outside it nothing starts; when it ends App Logger
  stops. Both exit with code 0.
- **Own diagnostic log** with levels and size-based rotation (`[log]` section,
  `--log-file`); a failed rotation keeps writing and retries.
- **Robustness.** Console output is always UTF-8 on Unix (non-ASCII log text never
  turns into `?`); a malformed URL hash does not break the dashboard.
- **Distribution.** Release archives for Linux x64/arm64, macOS arm64/x64 and Windows
  x64/arm64 with a bundled Java 25 runtime built with `jlink`, a plain multi-release
  JAR for Java 17+, and `SHA256SUMS`. A `Dockerfile` for building a container image.
- **Build.** JDK-only build (`java build/Build.java`) and an in-repo test kit; no
  third-party dependencies anywhere. The build writes reproducible `.tar.gz` archives
  itself, with every entry owned by root. The compile passes its own class path, so a
  stale `CLASSPATH` environment variable on the machine (an IBM Db2 client install on
  Windows can leave one) never reaches `javac`; the build prints a note when one is set.

### Security

- HTTP server hardened against slow clients: 32 worker threads; a request must arrive
  within 10 s and a response be read within 60 s; idle connections close after 10 s;
  at most 512 connections; request bodies are never read.
- Without a token, requests carrying `Forwarded`, `X-Forwarded-For`,
  `X-Forwarded-Host` or `X-Real-IP` are rejected with 403.
- `cors-origin` requires a `token`; tokens must be 8–256 printable ASCII characters.
- Symbolic links are not followed by default (`follow-symlinks`), so whoever can write
  a log directory cannot make App Logger serve other files.
- Text output (`/text`, `format=text`, `applogger tail`) replaces control characters
  with U+FFFD, so log content cannot inject terminal escape sequences.
- Scans run on watched worker threads with a 30 s timeout; `include`/`exclude` get a
  2 s matching budget per file per scan; any scan failure reports `error`.
- `?refresh=true` never queues behind a running scan.
- `setup` and `init` write the config with mode `600` on Linux and macOS and refuse to
  write through a symbolic link; `setup` installs a system service only when run as
  root/elevated, otherwise it prints the commands.
- Ad-hoc mode reads the token from `APPLOGGER_TOKEN`; a non-loopback `--host` needs a
  token.
- System services take their config only from `--config`, `APPLOGGER_CONFIG`, the
  system config directory or `<install>/conf`. On Linux and macOS, installation refuses
  Java runtimes, JARs and configs that are not root-owned or are writable by others
  (`--force` overrides with a warning); on Windows it warns about unsafe locations.
- Windows system services run the JVM with `-Xrs` and are restarted after a failed
  start (`sc failureflag`); helper programs are invoked by absolute path; the task XML
  is written to a randomly named temporary file.
- `dashboard = false` also disables `/assets/*`; asset names in 404 messages are
  truncated; `q` is limited to 200 code points.
- `APPLOGGER_CONFIG` and `--config` accept `~`; a missing `APPLOGGER_CONFIG` file is an
  error for service commands too.
- Releases are published only from tags whose commit is on `main`.

[Unreleased]: https://github.com/YarlisAISolutions/app-logger/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/YarlisAISolutions/app-logger/compare/v0.1.1...v0.2.0
[0.1.1]: https://github.com/YarlisAISolutions/app-logger/compare/v0.1.0...v0.1.1
[0.1.0]: https://github.com/YarlisAISolutions/app-logger/releases/tag/v0.1.0
