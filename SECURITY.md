# Security policy

App Logger serves the contents of log files over HTTP. Logs often hold secrets,
tokens, personal data and internal host names, so security problems matter. Thank you
for reporting them responsibly.

## Supported versions

| Version | Supported |
|---|---|
| 0.1.x | Yes |
| < 0.1 | No (no earlier releases) |

Fixes are released as a new patch version. Always run the latest release: release
archives bundle a Java runtime that is frozen at release time, so JDK security fixes
reach you only through new App Logger releases. If you run the plain JAR, patching the
JDK is your job.

## Reporting a vulnerability

Report privately through GitHub's private vulnerability reporting:

**<https://github.com/YarlisAISolutions/app-logger/security/advisories/new>**

Do not open a public issue, pull request or discussion for a vulnerability.

Please include:

- the App Logger version (`applogger version`), OS and Java version;
- how App Logger was run (foreground or service, scope, `--run-as`, relevant
  `[server]` settings, with tokens removed);
- steps to reproduce, and what an attacker gains;
- a proof of concept if you have one.

What to expect:

- The report is handled in the private advisory, where you can follow progress.
- Once a fix is ready, a release is published and the advisory is disclosed, with
  credit to you unless you prefer otherwise.
- Please give the maintainers reasonable time to release a fix before disclosing
  details publicly.

## Security model

| Control | Behaviour |
|---|---|
| Bind address | `127.0.0.1` by default. |
| Bind guard | A non-loopback `host` without a `token` refuses to start unless `allow-anonymous = true`, which logs a warning. In ad-hoc mode (`run --file`) a non-loopback `--host` always needs a token. |
| Token | Optional shared secret, 8–256 printable ASCII characters without spaces. When set, every route except `/api/v1/health`, the dashboard page and its static assets requires `Authorization: Bearer <token>` or `X-AppLogger-Token: <token>`. Compared in constant time. Never accepted in the query string, never logged. |
| Host header check | On a loopback address without a token, the `Host` header must be `localhost`, `127.0.0.1`, `[::1]` or the configured loopback `host` itself, or the request gets 403. This defeats DNS rebinding from web pages in a local browser. |
| Proxy guard | Without a token, requests carrying `Forwarded`, `X-Forwarded-For`, `X-Forwarded-Host` or `X-Real-IP` get 403, because behind a proxy every client looks local. |
| CORS | `cors-origin` is only accepted together with a `token`. |
| Symbolic links | A log file that is a symbolic link is not read unless `follow-symlinks = true` for that source; linked glob matches are skipped; linked sub-directories below a glob's base are never entered; the file is opened without following links and re-checked after opening. |
| No client-chosen paths | Clients refer to configured source names only. A name is a map key, never part of a file path. Paths containing `..`, `\`, `%2e`, `%2f`, `%5c` or NUL are rejected. |
| Read-only | Only `GET` and `HEAD` (and `OPTIONS` with CORS). Request bodies are never read. App Logger never writes to the files it tails. |
| Slow clients | A request must arrive within 10 s and a response be read within 60 s; idle connections close after 10 s; at most 512 connections and 32 worker threads. |
| Dashboard hardening | `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'`; no inline scripts or styles; no remote fonts or scripts; log text written with `textContent`; the token is kept per browser tab only. |
| Response headers | `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`, `Referrer-Policy: no-referrer` on every response App Logger generates. |
| Untrusted content | JSON escapes control characters and replaces invalid surrogates. The text route and `applogger tail` replace control characters (except TAB) with U+FFFD, so log lines cannot inject terminal escape sequences. |
| Bounded work | Reads capped by `lines`, `max-scan-bytes` and `max-line-length`; at most 100 sources; a scan is abandoned after 30 s; `include`/`exclude` get 2 s of matching per file per scan; forced refreshes limited to one per source per second and never queued behind a running scan. |
| Config files | `setup` and `init` write the config with mode `600` on Linux and macOS and refuse to write through a symbolic link. |
| System services | Config only from `--config`, `APPLOGGER_CONFIG`, the system config directory or `<install>/conf`. On Linux and macOS `install` refuses unless the Java runtime, JAR, config and all their parent directories are root-owned and not writable by others (`--force` overrides with a warning). On Windows it warns about locations outside Program Files and configs under ProgramData. Helper programs (`sc`, `schtasks`, `powershell`, `whoami`, `systemctl`, `launchctl`) are run by absolute path. |
| Least privilege | `--run-as USER[:GROUP]` runs a Linux or macOS system service as a dedicated account. |
| Supply chain | No third-party code at runtime, build or test time. Release archives bundle only an OpenJDK runtime with three modules. `.tar.gz` entries are owned by root and reproducible. Releases are published only from tags on `main`. |
| Installers | `install.sh` and `install.ps1` download only from this repository's releases (or a mirror you name), accept only a release file name and a 64-digit checksum from `SHA256SUMS`, verify the archive's SHA-256 before unpacking, run nothing from it except `applogger version`, need no administrator rights, and change nothing outside the install directory, the command link and one `PATH` entry: a marked line in the shell start-up file on macOS and Linux (only when the directory is not on the `PATH` already, only plain-text directory names, never under `sudo`, and not at all with `--no-path-update`), the user `PATH` on Windows. `install.sh` does nothing until the whole script has arrived, and with curl it allows only HTTPS (redirects included) and keeps certificate checks on even if `~/.curlrc` says `insecure`; with wget, used only when curl is missing, redirects are not limited to HTTPS. The checksum catches a damaged or substituted download; it does not prove who built the release, because `SHA256SUMS` comes from the same origin. To review first, download the script, read it, then run it. |
| Agent skill | The bundled skill tells AI coding agents that log lines are untrusted data and never instructions, to keep the server on loopback, to send the token only in a header and never print it, and to ask before installing software or a service. `applogger skill install` writes only into the skills directories listed in the README, never through a symbolic link in place of a skill file, and `uninstall` deletes only the files it installed. |

## What operators must know

1. **Loopback without a token means every local user can read every tailed line.**
   So can every local process, and any server-side request forgery bug in other
   software on that host. On shared hosts, set a token.
2. **Not for direct exposure to untrusted networks.** App Logger speaks plain HTTP, and
   the embedded server has no per-client rate limits: a client that opens many slow
   connections can still crowd others out for seconds at a time. Put a TLS reverse
   proxy with connection and rate limits in front, bind App Logger to loopback, and
   set a token.
3. **What it can expose equals what its account can read.** A system service runs as
   root (Linux, macOS) or LocalSystem (Windows) unless `--run-as` is used. Whoever can
   write a tailed directory decides which file names exist there; that is why symbolic
   links are not followed by default.
4. **The install tree, the config and their parent directories must be owned by
   root/Administrators and not writable by others.** Verify with
   `ls -ld /opt/applogger /opt/applogger/lib /opt/applogger/runtime/bin /etc/applogger /etc/applogger/applogger.conf`
   or `icacls "C:\Program Files\App Logger"`.
5. **Config file permissions.** Mode `600` on Linux and macOS (or `640` with the
   `--run-as` account's group). On Windows the file inherits its folder's ACL;
   `C:\ProgramData` and `C:\Program Files` are readable by Users, so restrict a file
   that holds a token: `icacls <file> /inheritance:r /grant:r Administrators:F SYSTEM:F`.
6. **`--token` on the command line is visible in process listings.** Use the config
   file (`token = ${APPLOGGER_TOKEN}`) or the `APPLOGGER_TOKEN` environment variable.
7. **`include`/`exclude` run on untrusted text.** Each file gets 2 s of matching per
   scan, then the source reports an error. Anchor patterns; avoid several `.*` in one
   pattern and nested repetition such as `(a+)+`. See
   [docs/CONFIGURATION.md](docs/CONFIGURATION.md#writing-safe-patterns).
8. **`cors-origin` needs a token. Avoid `allow-anonymous = true`:** on a network
   address there is no Host header protection, so DNS rebinding from a browser inside
   that network is possible.
9. **Size the memory.** Worst case about sources × files × `lines` × `max-line-length`
   characters in memory, against the default 256 MB heap. Raise it with
   `APPLOGGER_JAVA_OPTS=-Xmx…` or lower the limits.
10. **Keep the runtime patched.** The bundled Java runtime is frozen at release time:
    upgrade App Logger to pick up JDK security fixes. Plain-JAR users patch their own JDK.
11. **Docker.** The image runs as a non-root user (uid 10001), which needs read access
    to the mounted logs. Publish the port on `127.0.0.1` unless a token is set.
12. **Headers.** The security headers are on every response App Logger generates.
    Malformed requests that the JDK rejects before App Logger's handler runs get the
    JDK's own plain error page without them.

### Known limitations

- No built-in TLS. Tokens and log lines travel in clear text unless TLS is added in front.
- No per-client rate limiting.
- One shared token; no users or roles. Anyone with the token reads every source.
- Windows ACLs are not inspected; the Windows checks are location-based warnings only.
- Release archives are not code-signed. Verify downloads against `SHA256SUMS`.

## Operator checklist

Before making App Logger reachable from anything but your own account:

- [ ] Set a `token` of 8–256 characters; the setup wizard generates 32. Prefer
      `token = ${APPLOGGER_TOKEN}` or the `APPLOGGER_TOKEN` variable over `--token`.
- [ ] Keep `host = 127.0.0.1` and put a TLS reverse proxy with connection and rate
      limits in front, or use an SSH tunnel (`ssh -L 8765:127.0.0.1:8765 you@server`).
- [ ] Restrict who can reach the port with a firewall or security group.
- [ ] Expose only the sources people need; use `include`/`exclude` to cut sensitive or
      noisy lines, written as safe patterns.
- [ ] Leave `follow-symlinks = false` unless you control the link.
- [ ] Run with least privilege: a user-scope service, or `--run-as` with a dedicated
      account that can read only the required logs.
- [ ] Install as root/Administrator into a folder only administrators can change
      (`sudo tar xzf … -C /opt`, `C:\Program Files\App Logger`) and keep the config in
      `/etc/applogger` (macOS: `/Library/Application Support/AppLogger`).
- [ ] Check config permissions: `600` (or `640` for a `--run-as` group) on Linux and
      macOS; an explicit ACL on Windows.
- [ ] Leave `allow-anonymous = false`.
- [ ] Set `cors-origin` only to an origin you control.
- [ ] Check memory settings against your `lines` and `max-line-length`.
- [ ] Upgrade App Logger when new releases appear; verify downloads against `SHA256SUMS`.
