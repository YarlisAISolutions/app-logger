# Troubleshooting

Symptom → cause → fix. Start with the two commands that answer most questions:

```sh
applogger check --config /path/to/applogger.conf     # is the config valid, which files does each source read?
applogger tail <source> --config /path/to/applogger.conf --lines 20   # what does App Logger actually read?
```

## Contents

- [Turn on debug logging](#turn-on-debug-logging)
- [Where App Logger's own log is](#where-app-loggers-own-log-is)
- [Starting](#starting)
- [Sources](#sources)
- [Content](#content)
- [HTTP and the dashboard](#http-and-the-dashboard)
- [Background services](#background-services)
- [Installing](#installing)
- [Downloads on macOS and Windows](#downloads-on-macos-and-windows)
- [Questions](#questions)
- [Reporting a problem](#reporting-a-problem)

## Turn on debug logging

Set the level in the config and restart:

```ini
[log]
level = debug
```

Debug output adds one line per scan:

```text
2026-12-10T00:40:42.511Z INFO  App Logger 0.2.0 listening on http://127.0.0.1:8765
2026-12-10T00:40:42.518Z INFO  config /etc/applogger/applogger.conf, 8 source(s)
2026-12-10T00:40:42.530Z DEBUG source 'ps': ok
2026-12-10T00:40:42.538Z DEBUG scanned 'ps' at 2026-12-10T00:40:42.523879445Z: ok, 3 lines in 4 ms
2026-12-10T00:40:42.540Z WARN  source 'dir': not a regular file: /srv/app/logs/adir
2026-12-10T00:40:42.551Z WARN  source 'later': no file matches logs/later-*.log
2026-12-10T00:41:01.388Z INFO  source 'later': ok again
```

To also write the log to a file in the foreground: `applogger run --config FILE --log-file applogger.log`.

## Where App Logger's own log is

| How it runs | Log |
|---|---|
| Foreground (`applogger run`) | The terminal (stderr), plus `[log] file` or `--log-file` if set |
| Linux, systemd system service | `journalctl -u applogger.service -n 100` |
| Linux, systemd user service | `journalctl --user-unit applogger.service -n 100` |
| macOS, user (LaunchAgent) | `~/Library/Logs/AppLogger/applogger.log` |
| macOS, system (LaunchDaemon) | `/Library/Logs/AppLogger/applogger.log` |
| Windows, user (Task Scheduler) | `%LOCALAPPDATA%\AppLogger\logs\applogger.log` |
| Windows, system (service or task) | `%ProgramData%\AppLogger\logs\applogger.log`; service start-up errors also in Event Viewer > Windows Logs > System |

Replace `applogger` with your `--name` if you installed with one. `applogger service
status` prints the location for your installation.

## Starting

| Symptom | Cause | Fix |
|---|---|---|
| `cannot listen on 127.0.0.1:8765: the port is already in use` (exit 1) | Another process, often another App Logger, holds the port. | Change `[server] port` (`--port` in ad-hoc mode) or stop the other process. Linux: `ss -ltnp 'sport = :8765'`; macOS: `lsof -iTCP:8765 -sTCP:LISTEN`; Windows: `Get-NetTCPConnection -LocalPort 8765`. |
| `cannot listen on 10.254.254.254:8765: Cannot assign requested address (check that [server] host is an address of this machine and the port is allowed)` (exit 1) | `host` is not an IP address of this machine. | Use `127.0.0.1`, `0.0.0.0` or one of the machine's own addresses. |
| `refusing to listen on 0.0.0.0 without a token…` (exit 2) | Non-loopback `host` without `token`. | Set a `token` of 8–256 characters, bind to `127.0.0.1`, or set `allow-anonymous = true` on a trusted network (not recommended). |
| `--host 0.0.0.0 exposes the logs beyond this machine and needs a token (--token, or the APPLOGGER_TOKEN environment variable; …)` (exit 2) | Ad-hoc mode with a non-loopback `--host`. | `export APPLOGGER_TOKEN=…` (preferred: `--token` is visible in the process list) or pass `--token`. |
| `token: must be 8 to 256 characters long` / `token: may only contain printable ASCII characters without spaces` | Token too short, too long, or with spaces or non-ASCII characters. | Use 8–256 characters from `!` to `~`, for example the 32-character token `applogger setup` generates. |
| `cors-origin needs a token: without one any website could read the logs through the visitor's browser` | `cors-origin` without `token`. | Set a `token`, or remove `cors-origin`. |
| `refusing to write through a symbolic link: …` (`setup`, `init`) | The target config path is a symbolic link. | Write to the real file path. |
| `applogger: out of memory. Lower 'lines' or 'max-scan-bytes' for the source, or give the JVM more heap (APPLOGGER_JAVA_OPTS=-Xmx512m).` | The snapshots do not fit in the 256 MB heap. | Lower `lines`/`max-line-length`/`max-files`, or raise the heap as shown. |
| `configuration error` with `file:line:` messages (exit 2) | Invalid config. | Fix each listed line. See [CONFIGURATION.md](CONFIGURATION.md#error-messages). |
| `variable 'X' is not set (set it, or write ${X:-default})` | `${X}` without a value in this process's environment. | Export it, or add a fallback. |
| `no configuration file found. Looked for: …` | No file in the lookup order. | Pass `--config FILE`, or create one with `applogger setup` / `applogger init`. |
| `applogger: could not find the latest release at …` | `applogger upgrade` could not read the release list: no network, a proxy Java does not know about, or a mirror without `latest/download/SHA256SUMS`. A runtime built by `dist` on a JDK older than 22 cannot open HTTPS connections at all (`handshake_failure`); the release archives are built on Java 25 and can. | Give Java the proxy (`APPLOGGER_JAVA_OPTS="-Dhttps.proxyHost=… -Dhttps.proxyPort=…"`), or run the one-line installer the message prints: it upgrades the same install. |
| `applogger: no Java runtime found.` | Plain launcher without bundled runtime, `JAVA_HOME` or `java` on the `PATH`. | Use a release archive (it bundles Java) or install Java 17+. |
| Running `applogger` with no arguments prints help and exits 2 | No config was found and stdin is not a terminal (script, CI). | Pass `--config`, or run `applogger setup` in a terminal. |
| `--lines only applies together with --file…` | Ad-hoc options used with a config file. | Put the value in the config instead. |

## Sources

| Symptom | Cause | Fix |
|---|---|---|
| Status `missing` | Nothing matches the path. | Run `applogger check` to see the resolved path. Relative paths are relative to the **config file's directory**. Globs are case-sensitive on Linux and macOS. The source turns `ok` as soon as the file appears. |
| `missing` under a service, `ok` in your terminal | The service resolves `${VAR}` and `~` in its own environment and user account; Windows mapped drives exist only in a user session. | Use absolute local paths, or `${VAR:-default}`. |
| Status `error: permission denied: /path` | The account running App Logger cannot read the file. `check` shows `unreadable`. | Grant read access (for example group `adm` for `/var/log` on Debian/Ubuntu, or a read ACL on Windows), or run under an account that can read it. |
| Status `error: … is a symbolic link; set follow-symlinks = true for this source if you trust it` | The log path (or a glob match) is a symbolic link. Links are not followed by default, because whoever can write the directory could point one at any file App Logger can read. | Point `path` at the real file, or set `follow-symlinks = true` for that source if you control the link. Linked glob matches are skipped silently; a glob whose only matches are links shows `missing`. |
| Status `error: scan timed out after 30 s (blocked reading <path>)`, then `previous scan is still blocked (reading <path>)` | Reading the file hung, for example on a network file system that stopped answering. | Fix the storage; the source recovers by itself once the blocked read returns. |
| Status `error: include/exclude took too long on a line; simplify the pattern (avoid several .* and nested repetition)` | The pattern backtracks too much on a long line (2 s budget per file per scan). | Anchor it and avoid several `.*` and nested repetition; see [Writing safe patterns](CONFIGURATION.md#writing-safe-patterns). |
| Status `error: out of memory while reading; …` | The heap is too small for `lines` × `max-line-length`. | Lower them, or raise the heap with `APPLOGGER_JAVA_OPTS=-Xmx512m`. |
| Status `error: not a regular file: …` | The path is a directory. | Point at a file or use a glob such as `dir/*.log`. |
| Wrong file picked by a glob | `match = newest` uses the modification time. A compressed archive or another file may be newer. | Narrow the pattern (`app-*.log` instead of `app*`), or use `match = all` to see all candidates. |
| A new day's file is not shown yet | Globs are re-resolved on the next scan. | Wait one `interval`, or click **Scan now** (`refresh=true`). |
| Some lines were never shown | They were written and rotated away between two scans. App Logger shows snapshots, not every line. | Shorten `interval`. For complete delivery use a log shipper. |

## Content

| Symptom | Cause | Fix |
|---|---|---|
| Text looks like `l i n e   o n e` or has `\u0000` in JSON | UTF-16 file read as UTF-8 (PowerShell 5.1 `>` and `Out-File`, many Windows tools). | `charset = UTF-16` (file starts with a byte-order mark) or `UTF-16LE`. |
| `�` characters, or `Ã©` instead of `é` | Wrong 8-bit charset. | `charset = windows-1252` or `ISO-8859-1` for legacy files; `UTF-8` for modern ones. |
| Lines end with `…` | Longer than `max-line-length` (default 8192 characters). | Raise `max-line-length` (up to 1048576). |
| Fewer lines than expected and `truncated: true`; the dashboard says "Scan limit reached" | The last `lines` lines (after `include`/`exclude`) did not fit in `max-scan-bytes` (default 16 MB) from the end. Common with a rare `include` match. | Raise `max-scan-bytes` (up to 1GB) or lower `lines`. |
| `include` drops stack-trace lines | Filters work line by line; `at …` frames do not match. | Add `\tat ` or `Caused by:` to the pattern, or read the unfiltered source. |
| The `q` filter misses older matches | `q` filters only the lines already in the snapshot (the last `lines`). | Use a source with `include` and a larger `lines`. |
| A `#` and text after it appear in a value | There are no inline comments. | Move the comment to its own line. |

## HTTP and the dashboard

| Symptom | Cause | Fix |
|---|---|---|
| `401 unauthorized` | Token missing or wrong, or sent in the URL. | Send `Authorization: Bearer <token>` or `X-AppLogger-Token: <token>`. Query-string tokens are never accepted. |
| `403 Host header must be localhost, 127.0.0.1 or [::1]` | Loopback server without a token received a request with another `Host`, typically through a reverse proxy or a custom host name. | Set a token in `[server]` and send it with every request (from the client or the proxy). With a token the check is off. |
| `403 anonymous access is only for direct local clients; set [server] token to use App Logger behind a proxy` | No token, and the request carries `Forwarded`, `X-Forwarded-For`, `X-Forwarded-Host` or `X-Real-IP`: it came through a proxy. | Set a token. Authenticating users at the proxy is fine, but keep the App Logger token too. |
| `404` for `/assets/…` | `dashboard = false` also turns off the dashboard's assets. | Expected; use the API. |
| Text output shows `�` where the file has escape codes or other control characters | The text route and `applogger tail` replace control characters so log content cannot drive your terminal. | Expected. The JSON route keeps them, escaped (`\u001b`). |
| A plain HTML page `400 Bad Request … Bad request line` without App Logger's JSON | The JDK rejected a malformed request before App Logger saw it. | Fix the client. |
| A client is disconnected without a response | It did not send a complete request within 10 s, or did not read the response within 60 s. | Check the client and network; these limits protect the server from stalled clients. |
| `404` for `/` | `dashboard = false`. | Set it to `true`, or use the API. |
| `400 Invalid path` | The URL contains `..`, `\` or an encoded separator. | Use plain source names. |
| Text route answers `503` | The source has not finished its first scan. | Retry after `Retry-After` (1 s). |
| Dashboard asks for a token on every new tab | The token is stored per tab (session storage) by design. | Paste it again, or use a password manager. |
| Dashboard banner "Cannot reach App Logger" | Server stopped or network issue. | Check the process or service; the page retries automatically. |
| Browser JavaScript on another site cannot call the API | No CORS by default. | Set `[server] cors-origin` to that site's origin. |
| Connection refused from another machine | Default `host = 127.0.0.1`. | Set `host = 0.0.0.0` and a `token`, open the firewall, and add TLS in front. Or use an SSH tunnel: `ssh -L 8765:127.0.0.1:8765 you@server`. |

## Background services

| Symptom | Cause | Fix |
|---|---|---|
| `systemd is not running on this machine…` | No systemd (container, OpenRC, WSL without systemd). | `applogger service print` to adapt the unit, or run with `nohup` as printed. |
| `A system service needs root privileges` | `--scope system` without `sudo` (Linux, macOS). | Re-run with `sudo` as printed, or use `--scope user`. |
| `A system service needs administrator rights, and this terminal is not elevated` | Windows, `--scope system`. | Open PowerShell with **Run as administrator**. |
| `Refusing to install a system service: these files are not safe to run as root:` followed by paths | Linux/macOS: the Java runtime, JAR, config or a parent directory is not owned by root, is a symbolic link, or is writable by others. See the full message and fix below. | Unpack as root under `/opt`, keep the config in `/etc/applogger`, or fix ownership. |
| `No config file found for a system service. It only uses --config, APPLOGGER_CONFIG, /etc/applogger/applogger.conf or … - never ./applogger.conf or your user config, because the service runs as root.` | System scope ignores `./applogger.conf` and your user config. | `sudo install -m 600 -o root ~/.config/applogger/applogger.conf /etc/applogger/applogger.conf`, then install with `--config /etc/applogger/applogger.conf`. |
| `error: Config file not found: /nope.conf (from the APPLOGGER_CONFIG environment variable)` | `APPLOGGER_CONFIG` names a missing file. | Fix or unset `APPLOGGER_CONFIG`. |
| `--run-as needs --scope system on Linux or macOS…` | `--run-as` with user scope or on Windows. | Drop it, or use `--scope system` on Linux/macOS. |
| A `--run-as` service starts and fails, or sources show `permission denied` | The account cannot read the root-owned config or the logs. | `sudo chown root:<group> <config> && sudo chmod 640 <config>`; give the account read access to the logs (group or ACL). |
| Windows: `WARNING: … is outside Program Files and the Windows folder…` | The runtime, JAR or config is somewhere other accounts may be able to change. | Install to `C:\Program Files\App Logger`; check with the printed `icacls` command. |
| Windows: `WARNING: the config … is under C:\ProgramData, which Users can read by default…` | The warning is based on the location only and appears even after you restricted the file. | Run the printed `icacls … /inheritance:r /grant:r Administrators:F SYSTEM:F`, or keep the config in `C:\Program Files\App Logger\conf` (restrict it too if it holds a token). |
| Linux user scope: errors mentioning the bus or `XDG_RUNTIME_DIR` | No user service manager in this session (`su`, `sudo -u`). | Log in directly, or `sudo loginctl enable-linger "$USER"` and `export XDG_RUNTIME_DIR=/run/user/$(id -u)`. |
| Linux user service stops at logout | Lingering is off. | `sudo loginctl enable-linger <you>`. |
| Service keeps restarting | Config error, port in use, or the install folder was moved or deleted. | Read the service log (table above). `applogger check --config <file>`. Re-run `service install` from the current folder. |
| `status` says `not installed` but you installed it | Different `--scope` or `--name`. | Use the same `--scope` and `--name` as at install time. |
| macOS: `Loading … into launchd` fails | Invalid plist or a stale job. | `plutil -lint <plist>`; `launchctl print gui/$(id -u)/com.yarlis.applogger`. |
| Windows: `…marked for deletion but still exists` | `services.msc` or Event Viewer holds the service open. | Close them and run the command again. |
| Windows: `A native Windows service needs App Logger on Java 22 or newer` | Plain JAR on Java 17–21. | Use the release archive (bundles Java 25), or `--mode task`. |
| Windows: `--mode native needs --scope system` | Native services are machine-wide. | Add `--scope system`, or use the default task for user scope. |

### "Refusing to install a system service"

A real example, after unpacking the archive as a normal user:

```text
$ sudo /opt/applogger-bad/bin/applogger service install --scope system --config /etc/applogger/applogger.conf
error: Refusing to install a system service: these files are not safe to run as root:
  /opt/applogger-bad/runtime/bin/java - is not owned by root (owner uid 1000, gid 1000, mode 0755 (rwxr-xr-x))
  /opt/applogger-bad/runtime/bin - is not owned by root (owner uid 1000, gid 1000, mode 0755 (rwxr-xr-x))
  /opt/applogger-bad/runtime - is not owned by root (owner uid 1000, gid 1000, mode 0755 (rwxr-xr-x))
  /opt/applogger-bad - is not owned by root, is writable by group 1000 (owner uid 1000, gid 1000, mode 0775 (rwxrwxr-x))
  /opt/applogger-bad/lib/applogger.jar - is not owned by root (owner uid 1000, gid 1000, mode 0644 (rw-r--r--))
  /opt/applogger-bad/lib - is not owned by root (owner uid 1000, gid 1000, mode 0755 (rwxr-xr-x))
The service runs as root: whoever can change these files can run code or read any file as root.
Fix it in one of these ways:
  - install App Logger in a root-owned location such as /opt or /usr/local and keep the config in /etc/applogger; extract release archives as root (sudo tar -xzf applogger-*.tar.gz -C /opt);
  - or make the listed paths root-owned and not writable by others: sudo chown -R root:root <dir>; sudo chmod -R go-w <dir>.
To install anyway (not recommended), add --force.
```

The reliable fix is a fresh, root-owned copy:

```sh
sudo tar xzf applogger-0.2.0-linux-x64.tar.gz -C /opt          # entries are owned by root
sudo mv /opt/applogger-0.2.0-linux-x64 /opt/applogger
sudo install -d -m 755 -o root /etc/applogger
sudo install -m 600 -o root ~/.config/applogger/applogger.conf /etc/applogger/applogger.conf
sudo /opt/applogger/bin/applogger service install --scope system --config /etc/applogger/applogger.conf
```

Check by hand with `ls -ld` on every listed path: the owner must be `root`, and there
must be no `w` for group (unless the group is `root`, or `admin` on macOS) or others.

More in [SERVICES.md](SERVICES.md#troubleshooting).

## Installing

Problems with the one-line installers (`install.sh`, `install.ps1`).

| Symptom | Cause | Fix |
|---|---|---|
| `applogger: command not found` right after installing (macOS, Linux) | The installer added `~/.local/bin` to the `PATH` in your shell start-up file, but the terminal you ran it from keeps its old `PATH`. | Open a new terminal, or run the line the installer printed (`export PATH="$HOME/.local/bin:$PATH"`), or use the full path `~/.local/bin/applogger`. |
| Still not found in a new terminal (macOS, Linux) | The start-up file was not changed (`--no-path-update`, `sudo`, an unwritable file), or your shell reads a different file than the one named in the installer's output. | Add `export PATH="$HOME/.local/bin:$PATH"` to the file your shell reads (`~/.zshrc`, `~/.bashrc`, `~/.bash_profile`, `~/.profile`). |
| `applogger` is not recognised in another window (Windows) | Terminals that were already open keep their old `PATH`. | Open a new terminal. |
| `could not download …/SHA256SUMS` | No release yet, a pinned version that does not exist, no network, or a proxy. | Check the [releases page](https://github.com/YarlisAISolutions/app-logger/releases). Behind a proxy set `https_proxy`. Or download the archive yourself and use `--archive FILE` / `-Archive FILE`. |
| `checksum mismatch` | The download was cut short or changed on the way. | Run the installer again. If it repeats, do not install; report it. |
| `this release has no build for …` | No bundled runtime for your OS or CPU. | Use the plain JAR with your own Java 17 or newer (README, "Plain JAR"). |
| `this system uses musl libc (Alpine)` | The bundled Java runtime needs glibc. | `apk add openjdk17-jre-headless`, then run the plain JAR. |
| `… exists and is not an App Logger installation` | The install directory holds something else. | Choose another directory with `--dir` / `-InstallDir`. |
| `the downloaded App Logger does not run on this machine` | The bundled runtime cannot start here (very old OS, missing system library). | Nothing was changed. Use the plain JAR with your own Java. |
| Windows: `App Logger in … is in use, so it cannot be replaced` | App Logger is running from that folder. | `applogger service stop`, or close the window that runs it, then run the installer again. |
| Windows: `running scripts is disabled on this system` | You saved `install.ps1` and ran it as a file under a restricted execution policy. | Use the one-liner (`irm … \| iex`), or `powershell -ExecutionPolicy Bypass -File install.ps1`. |
| `--setup needs a terminal` | The installer was run without one (CI, a script). | Run `applogger setup` yourself in a terminal, or write the config and use `applogger service install`. |
| A system service refuses the files of a per-user install | A system service needs root-owned files. | Install system-wide as root: `… \| sudo sh -s -- --dir /opt/applogger --bin-dir /usr/local/bin`. |

To remove App Logger: `applogger service uninstall` if a service is installed, then
delete the install directory (`~/.local/share/applogger`, or
`%LOCALAPPDATA%\Programs\AppLogger`) and the `~/.local/bin/applogger` link, and remove
the line marked `# Added by the App Logger installer` from your shell start-up file
(Windows: remove the `bin` entry from your user `PATH`). `applogger skill uninstall` removes
the agent skill.

## Downloads on macOS and Windows

The release archives are **not** code-signed or notarised. The one-line installers
avoid the prompts below, because files fetched by `curl` or PowerShell are not
marked as downloaded from the internet the way a browser download is.

### macOS: "cannot be opened" or "is damaged"

Files downloaded with a browser carry the `com.apple.quarantine` attribute, and
Gatekeeper blocks unsigned executables that have it, including the bundled
`runtime/bin/java`. After checking the archive against `SHA256SUMS`, remove the
attribute from the unpacked folder:

```sh
xattr -dr com.apple.quarantine applogger-0.2.0-macos-arm64
```

Downloads made with `curl` are normally not quarantined.

### Windows: SmartScreen or "Windows protected your PC"

Unsigned files downloaded from the internet carry a "Mark of the Web". Before
unpacking, check the hash, then unblock the archive so the extracted files do not
inherit the mark:

```powershell
Get-FileHash applogger-0.2.0-windows-x64.zip -Algorithm SHA256
Unblock-File applogger-0.2.0-windows-x64.zip
```

Or right-click the `.zip` > **Properties** > tick **Unblock** > **OK**. If a SmartScreen
dialog still appears, choose **More info** > **Run anyway** only when the checksum
matched.

## Questions

**Does App Logger lock my log file?**
No. Each scan opens the file read-only and closes it. On Windows the file is opened
with read, write and delete sharing, so the application can keep writing and its
logging framework can rename or delete the file during rotation.

**Does it read the whole file?**
No. It reads backwards from the end and stops after `lines` lines or `max-scan-bytes`
bytes. A 10 GB file costs the same as a 10 MB file.

**Does it keep a position or state between scans?**
No. Each scan starts fresh from the current end of the file. That makes rotation and
truncation harmless.

**How much memory does it use?**
The launchers and services start the JVM with `-Xms16m -Xmx256m -XX:+UseSerialGC`.
Snapshots are held in memory; the worst case is about sources × files per source ×
`lines` × `max-line-length` characters. Add JVM options with the `APPLOGGER_JAVA_OPTS`
environment variable (foreground launchers only; services use the fixed set).

**Why does a symbolic link to my log show an error?**
Links are not followed unless you set `follow-symlinks = true` for that source. A
system service often runs as root, and whoever can write the log directory could
otherwise link `app.log` to any file on the machine.

**Can I put App Logger behind nginx or another reverse proxy?**
Yes, with a token. Without a token, proxied requests (with `Forwarded` or
`X-Forwarded-*` headers) are rejected, because every client would look local.

**Can it follow a file live like `tail -f`?**
Not yet. Set a short `interval`, a short dashboard refresh, or use `refresh=true`.
Streaming is on the [roadmap](../README.md#roadmap).

**Does it speak HTTPS?**
No. Put a reverse proxy that terminates TLS in front of it, or use an SSH tunnel.

## Reporting a problem

Open an [issue](https://github.com/YarlisAISolutions/app-logger/issues) with:

- `applogger version` output;
- the command you ran and its full output;
- the relevant part of App Logger's own log at `level = debug`;
- your config with tokens and private paths removed.

Report security problems privately instead; see [SECURITY.md](../SECURITY.md).
