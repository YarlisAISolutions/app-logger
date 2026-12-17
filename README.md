<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="brand/logo-horizontal-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="brand/logo-horizontal-light.svg">
    <img alt="App Logger" src="brand/logo-horizontal-light.svg" width="360">
  </picture>
</p>

<p align="center"><strong>Tail any log. Any app. Any OS.</strong></p>

<p align="center">
App Logger reads the last <em>N</em> lines of any application's log files on a schedule and serves them over HTTP as JSON, plain text and a built-in dashboard, in the foreground or as an always-on background service on Windows, macOS and Linux.
</p>

<p align="center">
  <a href="https://github.com/YarlisAISolutions/app-logger/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/YarlisAISolutions/app-logger/actions/workflows/ci.yml/badge.svg"></a>
  <a href="LICENSE"><img alt="Licence: Apache-2.0" src="https://img.shields.io/badge/licence-Apache--2.0-blue.svg"></a>
  <img alt="Java 17+" src="https://img.shields.io/badge/Java-17%2B-orange.svg">
  <img alt="Zero dependencies" src="https://img.shields.io/badge/dependencies-zero-brightgreen.svg">
</p>

![The App Logger dashboard in dark mode, showing five sources and the last 200 lines of a Tomcat log](brand/screenshots/dashboard-dark.png)

<sub>Also available: [light theme](brand/screenshots/dashboard-light.png) and [mobile layout](brand/screenshots/dashboard-mobile.png).</sub>

App Logger is one JAR with no third-party libraries. Release archives bundle a small Java runtime, so the target machine needs nothing installed. You point it at log files (a path or a glob such as `catalina.*.log`), and it keeps a fresh, bounded copy of their last lines in memory. Anyone you allow can read them at `http://127.0.0.1:8765/` without a shell on the box.

## Contents

- [What it does](#what-it-does)
- [Quick start](#quick-start)
- [Complete example: Tomcat on Linux and Windows](#complete-example-tomcat-on-linux-and-windows)
- [How it works](#how-it-works)
- [Configuration](#configuration)
- [HTTP API](#http-api)
- [Dashboard](#dashboard)
- [Run it as a background service](#run-it-as-a-background-service)
- [Upgrading](#upgrading)
- [Use it with AI coding agents](#use-it-with-ai-coding-agents)
- [CLI reference](#cli-reference)
- [Security model](#security-model)
- [Platform support](#platform-support)
- [Build from source](#build-from-source)
- [Project layout and architecture](#project-layout-and-architecture)
- [Troubleshooting and FAQ](#troubleshooting-and-faq)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [Licence](#licence)
- [About the author](#about-the-author)

## What it does

App Logger answers one request well: *show me the last N lines of this application's log, over HTTP, without a shell on the box.*

- **Tails files by path or glob.** Every scan re-resolves the path, so daily rotation (`catalina.2026-12-09.log`) is handled without extra setup.
- **Reads from the end, never the whole file.** Cost depends on how many lines you want, not on file size.
- **Serves snapshots.** A JSON API for scripts, monitoring probes and AI agents; a plain-text route for `curl`; a dashboard for people.
- **Filters.** Per source, keep only lines matching a regex (`include`) and drop others (`exclude`). Per request, a case-insensitive substring filter (`q`).
- **Installs itself as a service.** One command registers a systemd unit, a launchd job, a native Windows service or a Task Scheduler task.
- **Runs when you want it to.** Always (from boot or login), on demand (only when you start it), or on a schedule (for example 08:00–18:00 on weekdays).
- **Secure by default.** Listens on `127.0.0.1` only. Anything wider needs a token.

### When to use it

- **Locked-down Windows servers** where you cannot install Node.js, Python or a log agent, and support staff have no RDP access.
- **Legacy Java hosts** (Tomcat, JBoss/WildFly, batch jobs) whose logs are plain files with daily rotation.
- **Support and QA teams** who need to read a stack trace without SSH.
- **A quick health page** that shows the newest lines of several logs on one host.
- **Machines and agents** that need a small, stable JSON endpoint returning bounded, recent text.

### What it is not

- **Not a log shipper.** It does not deliver every line anywhere and keeps no read positions. Lines that are written and rotated away between two scans are never seen. Use Fluent Bit, Vector or Grafana Alloy when every line matters.
- **Not a search engine.** There is no index and no query language beyond `include`/`exclude` regexes and the `q` substring filter. Use lnav or a log platform for search.
- **Not storage.** Snapshots live in memory and are replaced on every scan.
- **Not a streaming viewer.** It serves interval snapshots; `refresh=true` forces a fresh one. There is no `tail -f` stream.

The landscape and the reasons behind each design decision are in [docs/RESEARCH.md](docs/RESEARCH.md).

## Quick start

### Install in one line

**macOS and Linux:**

```sh
curl -fsSL https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.sh | sh
```

**Windows (PowerShell):**

```powershell
irm https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.ps1 | iex
```

Then follow the guided setup. It asks which log files to tail, the port, who may connect and how to run it (in the foreground or as a background service), and every question has a default:

```sh
applogger setup
```

What the installer does, and does not do:

- It picks the archive for your OS and CPU, which bundles its own Java runtime, and downloads it from this repository's [releases](https://github.com/YarlisAISolutions/app-logger/releases).
- It checks the archive's SHA-256 against the release's `SHA256SUMS` and stops on a mismatch. That catches a damaged or swapped download. It cannot prove who built the release, because the checksums come from the same place as the archive.
- It runs the new version once (`applogger version`) before it replaces an existing install, so a build that does not run on your machine never overwrites one that does.
- It needs no administrator rights. It installs to `~/.local/share/applogger` and links the command into `~/.local/bin` (Windows: `%LOCALAPPDATA%\Programs\AppLogger`).
- It puts the command on your `PATH`, which is the only environment variable App Logger needs: there is no `JAVA_HOME` to set, because the archive brings its own Java.

  | OS | What it changes | When `applogger` works |
  |---|---|---|
  | Windows | Adds `…\AppLogger\bin` to your **user** `PATH` (registry), once, keeping what is there. | In the same PowerShell window right away, and in every new window. |
  | macOS | If `~/.local/bin` is not on the `PATH`: adds one `export PATH=…` line to `~/.zshrc` (zsh), or for bash to the login file bash reads (`~/.bash_profile`, else `~/.bash_login`, else `~/.profile`). | In every new terminal. |
  | Linux | The same, in `~/.bashrc` (bash), `~/.zshrc` (zsh) or `~/.profile`; for fish, `~/.config/fish/conf.d/applogger.fish`. Many distributions already have `~/.local/bin` on the `PATH`, and then nothing is changed. | In every new terminal, or at once when it was already on the `PATH`. |

  On macOS and Linux a script cannot change the terminal it was started from, so for that one window the installer prints the line to run (`export PATH="$HOME/.local/bin:$PATH"`), and every command it suggests uses the full path, so it works immediately either way. The line is added once, never twice. Use `--no-path-update` (Windows: `-NoPathUpdate`) to leave your `PATH` alone; it is also left alone under `sudo`, where the home directory can be someone else's.
- Running it again upgrades in place and keeps a `conf/applogger.conf` in the install directory. On Windows it refuses to replace an App Logger that is running and tells you to stop it first. Once installed, [`applogger upgrade`](#upgrading) does the same for you.

Options go after `sh -s --`, or in environment variables:

| `install.sh` | `install.ps1` | Environment variable | Meaning |
|---|---|---|---|
| `--version 0.1.1` | `-Version 0.1.1` | `APPLOGGER_VERSION` | Install this release instead of the latest. |
| `--dir DIR` | `-InstallDir DIR` | `APPLOGGER_INSTALL_DIR` | Install directory. |
| `--bin-dir DIR` | | `APPLOGGER_BIN_DIR` | Where the `applogger` command link goes. |
| `--no-path-update` | `-NoPathUpdate` | `APPLOGGER_NO_PATH_UPDATE=1` | Leave the `PATH` alone (shell start-up file; on Windows the user `PATH`). |
| `--base-url URL` | `-BaseUrl URL` | `APPLOGGER_BASE_URL` | A release mirror: an `https` URL or a local directory laid out like the releases page. |
| `--archive FILE` | `-Archive FILE` | | Install an archive you already downloaded (offline). A `FILE.sha256` next to it is checked. |
| `--setup` | `-Setup` | | Start `applogger setup` when the install is done. |
| `--quiet` | `-Quiet` | | Print errors only. |

```sh
# a pinned version, then straight into the guided setup
curl -fsSL https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.sh | sh -s -- --version 0.1.1 --setup

# system-wide, root-owned (what a system service requires)
curl -fsSL https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.sh | sudo sh -s -- --dir /opt/applogger --bin-dir /usr/local/bin
```

```powershell
# with arguments, run the script as a block instead of piping it to iex
& ([scriptblock]::Create((irm https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.ps1))) -Version 0.1.1 -Setup
```

Prefer to read a script before you run it? Download it, read it, then run it: `curl -fsSLO https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.sh && less install.sh && sh install.sh`.

To uninstall: `applogger service uninstall` if you installed a service, then delete the install directory and the `~/.local/bin/applogger` link, and remove the line marked `# Added by the App Logger installer` from your shell start-up file (Windows: delete the folder and remove its `bin` entry from your user `PATH`).

Alpine Linux (musl) and other platforms without a bundled build: use the [plain JAR](#b-plain-jar-your-own-java-17-or-newer).

### Other ways to install

Each ends with App Logger listening on `http://127.0.0.1:8765/`.

### a) Release archive (bundled Java, nothing to install)

Download the archive for your machine from the [releases page](https://github.com/YarlisAISolutions/app-logger/releases).

| OS | CPU | Archive |
|---|---|---|
| Linux | x64 | `applogger-0.1.1-linux-x64.tar.gz` |
| Linux | arm64 | `applogger-0.1.1-linux-arm64.tar.gz` |
| macOS | Apple silicon | `applogger-0.1.1-macos-arm64.tar.gz` |
| macOS | Intel | `applogger-0.1.1-macos-x64.tar.gz` |
| Windows | x64 | `applogger-0.1.1-windows-x64.zip` |
| Windows | arm64 | `applogger-0.1.1-windows-arm64.zip` |

`SHA256SUMS` on the same page lists the checksum of every file.

**Linux and macOS:**

1. Download the archive and the checksums:
   ```sh
   curl -LO https://github.com/YarlisAISolutions/app-logger/releases/download/v0.1.1/applogger-0.1.1-linux-x64.tar.gz
   curl -LO https://github.com/YarlisAISolutions/app-logger/releases/download/v0.1.1/SHA256SUMS
   ```
2. Verify it (on macOS use `shasum -a 256 --ignore-missing -c SHA256SUMS`):
   ```sh
   sha256sum --ignore-missing -c SHA256SUMS
   ```
3. Unpack it as root to a stable location. A background service runs from wherever you unpack it, so do not use a temporary folder. Every entry in the archive is owned by root (`0:0`), so this gives a root-owned tree, which a system service requires:
   ```sh
   sudo tar xzf applogger-0.1.1-linux-x64.tar.gz -C /opt
   sudo mv /opt/applogger-0.1.1-linux-x64 /opt/applogger
   sudo ln -s /opt/applogger/bin/applogger /usr/local/bin/applogger   # optional: put it on the PATH
   ```
4. Run the setup wizard. Press Enter to accept a default:
   ```sh
   applogger setup
   ```

On macOS, a browser download is quarantined by Gatekeeper; see [macOS says the app "cannot be opened"](#macos-says-cannot-be-opened).

**Windows (PowerShell):**

1. Download and check:
   ```powershell
   Invoke-WebRequest https://github.com/YarlisAISolutions/app-logger/releases/download/v0.1.1/applogger-0.1.1-windows-x64.zip -OutFile applogger-0.1.1-windows-x64.zip
   Get-FileHash applogger-0.1.1-windows-x64.zip -Algorithm SHA256   # compare with SHA256SUMS
   ```
2. Unpack it to `C:\Program Files\App Logger` from an elevated prompt (right-click PowerShell > Run as administrator). Only administrators can change files there, which matters if you later run App Logger as a system service. Never use a folder created directly under `C:\` or in a user profile for a system service: other accounts can write there by default.
   ```powershell
   Expand-Archive applogger-0.1.1-windows-x64.zip -DestinationPath 'C:\Program Files'
   Rename-Item 'C:\Program Files\applogger-0.1.1-windows-x64' 'App Logger'
   ```
3. Run the wizard:
   ```powershell
   & 'C:\Program Files\App Logger\bin\applogger.bat' setup
   ```

A real wizard session looks like this (answers typed after each prompt; an empty answer takes the `[default]`):

```text
$ applogger setup
App Logger 0.1.1 setup
Press Enter to accept the [default] answer.

Log file 1
Path of the log file (a glob such as /var/log/app/*.log is fine): /var/log/myapp/app.log
Short name for this log (used in URLs) [app]:
How many of the last lines to show [200]:
How often to re-read it (e.g. 30s, 2m, 1h) [2m]: 30s
Add another log file? [y/N]:

HTTP port [8765]:

Who may open the dashboard and the API?
  1) Only this machine (127.0.0.1) - recommended
  2) Any machine on the network (0.0.0.0), protected by a generated token
Choice [1]:

Save the configuration to [/home/you/.config/applogger/applogger.conf]:
Saved /home/you/.config/applogger/applogger.conf

How should App Logger run?
  1) Run now in this terminal (stop with Ctrl+C)
  2) Install as a background service for this user (starts when you log in)
  3) Install as a system service (starts at boot; needs administrator/sudo)
  4) Just save the configuration
Choice [1]: 4
Start it any time with:
  applogger run --config "/home/you/.config/applogger/applogger.conf"
```

The file it wrote:

```ini
# App Logger configuration, written by 'applogger setup' on 2026-12-09
# Values are literal (backslashes are fine); '$$' is a literal '$'.
# Validate after editing with: applogger check --config <this file>

[server]
host = 127.0.0.1
port = 8765

[source:app]
path = /var/log/myapp/app.log
lines = 200
interval = 30s
```

If you choose option 2 ("any machine on the network"), the wizard writes `host = 0.0.0.0` and a random 32-character `token`, and prints the token once. On Linux and macOS the wizard (and `applogger init`) writes the file owner-only (mode `600`) and refuses to write through a symbolic link; on Windows the file inherits the folder's permissions.

Run mode 3 (system service) needs root or an elevated prompt. Without them, the wizard saves your file and prints the exact commands instead of installing:

```text
A system service runs as root/SYSTEM and must use a configuration file owned by an
administrator. Your configuration is saved; to install the service, run:
  sudo mkdir -p "/etc/applogger" && sudo install -m 600 -o root "/home/you/.config/applogger/applogger.conf" "/etc/applogger/applogger.conf"
  sudo "/opt/applogger/bin/applogger" service install --scope system --config "/etc/applogger/applogger.conf"
```

Run as root (`sudo applogger setup`), the wizard offers the system config directory (`/etc/applogger/applogger.conf`) as the save location and installs the service directly.

The default save location is your user configuration directory, which is part of the [lookup order](#configuration), so a plain `applogger` (no arguments) starts serving with it.

### b) Plain JAR (your own Java 17 or newer)

Use this when the machine already has Java and you prefer a single file.

1. Download `applogger-0.1.1.jar` from the [releases page](https://github.com/YarlisAISolutions/app-logger/releases).
2. Check your Java: `java -version` must report 17 or newer.
3. Run any command with `java -jar`:
   ```sh
   java -jar applogger-0.1.1.jar version
   java -jar applogger-0.1.1.jar setup
   ```

```text
$ java -jar applogger-0.1.1.jar version
App Logger 0.1.1
Java 21.0.13.1 (Ubuntu)
OS   Linux 6.18.44-fc-v1478 (x64)
```

Everything works the same as with the archive. The one difference: a native Windows service needs Java 22 or newer; on Java 17–21 a Windows system service falls back to Task Scheduler ([details](#windows-native-service-from-pure-java)).

### c) One command, no configuration file

Ad-hoc mode builds an in-memory configuration from options:

```sh
applogger run --file /path/to/app.log --lines 100 --interval 30s
```

```text
2026-12-10T00:43:04.733Z INFO  App Logger 0.1.1 listening on http://127.0.0.1:8765
```

- `--file` may be repeated and accepts globs (quote them so your shell does not expand them).
- The source name is derived from the file name: `app.log` becomes `app`.
- A non-loopback `--host` needs a token. Prefer the `APPLOGGER_TOKEN` environment variable to `--token`: command-line arguments are visible to every local user in the process list.
- `applogger --file app.log` is shorthand for `applogger run --file app.log`.
- Stop with Ctrl+C.

### d) npx (when Node.js is already there)

On a machine that has Node.js 18 or newer, `npx` can install and run App Logger in one step:

```sh
npx @app-logger/app-logger setup
npx @app-logger/app-logger run --file /path/to/app.log
```

The npm package holds a small launcher and no Java. On first use it downloads the release archive from (a), checks its SHA-256 against the release's `SHA256SUMS`, and unpacks it into the same directory the one-line installer uses (`~/.local/share/applogger`; Windows: `%LOCALAPPDATA%\Programs\AppLogger`). Later runs reuse it. Everything after the package name goes to `applogger` unchanged. It does not link the command or change your `PATH`, and App Logger itself never needs Node.js. Details, environment variables and how to uninstall: [npm/README.md](npm/README.md).

After the first install it prints the `PATH` and environment variable lines for your OS and shell (bash, zsh, fish, PowerShell, Command Prompt), filled in and ready to paste; see [npm/README.md](npm/README.md#set-up-your-environment).

The package is published to npm by hand after a release, so a new version can reach npm later than the releases page. Until it is there, the same launcher runs from a checkout of this repository: `node npm/bin/applogger.js <arguments>`.

### See it work

In a second terminal:

```sh
curl -s http://127.0.0.1:8765/api/v1/health
```
```json
{"status":"UP","version":"0.1.1"}
```

```sh
curl -s http://127.0.0.1:8765/api/v1/sources
```
```json
{"sources":[{"name":"app","label":"app","path":"/var/log/myapp/app.log","status":"ok","error":null,"scannedAt":"2026-12-10T00:43:04.746981767Z","nextScanAt":"2026-12-10T00:43:34.756511937Z","scanDurationMs":9,"intervalMs":30000,"linesRequested":100,"fileCount":1,"lineCount":100}]}
```

```sh
curl -s "http://127.0.0.1:8765/api/v1/sources/app/text?lines=3"
```
```text
2026-12-09 14:59:57.199 WARN  4127 --- [nio-8080-exec-8] c.acme.orders.OrderController : slow query (2199 ms): select * from orders
2026-12-09 15:00:00.200 INFO  4127 --- [nio-8080-exec-1] c.acme.orders.OrderController : GET /api/orders/1200 -> 200 in 50ms
2026-12-09 15:00:04.211 ERROR 4127 --- [nio-8080-exec-3] c.acme.orders.OrderController : payment declined for order 1201
```

Then open <http://127.0.0.1:8765/> in a browser for the [dashboard](#dashboard).

## Complete example: Tomcat on Linux and Windows

Tomcat writes one `catalina.<date>.log` per day. The glob `catalina.*.log` with `match = newest` always picks today's file. A second source reads the same file but keeps only errors and warnings.

### Linux

`/etc/applogger/applogger.conf`:

```ini
# App Logger - Tomcat on Linux
[server]
host = 127.0.0.1
port = 8765

[defaults]
lines = 500
interval = 1m

# Everything Tomcat writes to today's catalina file.
[source:tomcat]
label = Tomcat (catalina)
path = /opt/tomcat/logs/catalina.*.log
match = newest

# Only errors and warnings from the same file.
[source:tomcat-errors]
label = Tomcat errors and warnings
path = /opt/tomcat/logs/catalina.*.log
match = newest
lines = 100
include = SEVERE|ERROR|WARNING|Exception
```

1. Validate it. `check` resolves every glob and shows which file each source reads:
   ```text
   $ applogger check --config /etc/applogger/applogger.conf
   Config:  /etc/applogger/applogger.conf
   Server:  http://127.0.0.1:8765/  (no token, this machine only)

   SOURCE         FILE                                      STATUS  SIZE   LINES  INTERVAL
   tomcat         /opt/tomcat/logs/catalina.2026-12-09.log  ok      862 B  500    1m
   tomcat-errors  /opt/tomcat/logs/catalina.2026-12-09.log  ok      862 B  100    1m

   Configuration OK: 2 sources
   ```
2. Try the filter once from the terminal:
   ```text
   $ applogger tail tomcat-errors --config /etc/applogger/applogger.conf
   09-Dec-2026 11:02:13.512 SEVERE [http-nio-8080-exec-4] org.apache.catalina.core.StandardWrapperValve.invoke Servlet.service() for servlet [dispatcher] threw exception
   	java.lang.IllegalStateException: Payment gateway timeout
   09-Dec-2026 11:02:14.001 WARNING [main] org.apache.catalina.loader.WebappClassLoaderBase.clearReferencesThreads The web application [orders] appears to have started a thread named [pool-2] but has failed to stop it.
   ```
   `include` works line by line: the exception line matched `Exception`, the `at com.acme…` stack frame below it did not and was dropped. Use the unfiltered `tomcat` source to read whole stack traces.
3. Install it as a system service that starts at boot, running as a dedicated low-privilege account instead of root. The config file and `/opt/applogger` must be owned by root (App Logger refuses otherwise); the account only needs to read the config and Tomcat's logs:
   ```sh
   sudo useradd --system --no-create-home --shell /usr/sbin/nologin applogger
   sudo chown root:applogger /etc/applogger/applogger.conf && sudo chmod 640 /etc/applogger/applogger.conf
   sudo setfacl -R -m u:applogger:rX /opt/tomcat/logs    # read access to the existing logs
   sudo setfacl -d -m u:applogger:rX /opt/tomcat/logs    # ... and to the files Tomcat creates later
   sudo applogger service install --scope system --run-as applogger --config /etc/applogger/applogger.conf
   ```
4. Check it:
   ```sh
   applogger service status --scope system
   curl -s http://127.0.0.1:8765/api/v1/health
   journalctl -u applogger.service -f
   ```

Without `--run-as`, a system service runs as root. Alternatively use `--scope user` and run `sudo loginctl enable-linger <you>` once so it starts at boot.

### Windows

`C:\Program Files\App Logger\conf\applogger.conf` (the `conf` folder of the installation, one of the places a system service looks for its config):

```ini
# App Logger - Tomcat on Windows
[server]
host = 127.0.0.1
port = 8765

[defaults]
lines = 500
interval = 1m

[source:tomcat]
label = Tomcat (catalina)
path = C:\Program Files\Apache Software Foundation\Tomcat 10.1\logs\catalina.*.log
match = newest

[source:tomcat-errors]
label = Tomcat errors and warnings
path = C:\Program Files\Apache Software Foundation\Tomcat 10.1\logs\catalina.*.log
match = newest
lines = 100
include = SEVERE|ERROR|WARNING|Exception
```

Write the path exactly as Explorer shows it: no quotes, single backslashes. Matching is case-insensitive on Windows.

In an **elevated** PowerShell (right-click > Run as administrator):

1. Point a variable at the launcher:
   ```powershell
   $al = 'C:\Program Files\App Logger\bin\applogger.bat'
   $conf = 'C:\Program Files\App Logger\conf\applogger.conf'
   ```
2. Validate:
   ```powershell
   & $al check --config $conf
   ```
3. Install as a native Windows service (the release archive bundles Java 25, so `--mode auto` picks the native service):
   ```powershell
   & $al service install --scope system --config $conf
   ```
   With the installation and config under `C:\Program Files`, no location warning is printed. If you keep the config in `C:\ProgramData\AppLogger` instead, App Logger warns that Users can read that folder and prints the `icacls` command to restrict the file. `C:\Program Files` is readable by Users too, and App Logger does not inspect ACLs, so if the file holds a `token`, restrict it wherever it lives:
   ```powershell
   icacls $conf /inheritance:r /grant:r Administrators:F SYSTEM:F
   ```
4. Check it:
   ```powershell
   & $al service status --scope system
   Invoke-RestMethod http://127.0.0.1:8765/api/v1/health
   Get-Content -Wait -Tail 50 C:\ProgramData\AppLogger\logs\applogger.log
   ```

The service appears in `services.msc` as **App Logger** (service name `AppLogger`), runs as LocalSystem, starts automatically, and restarts after a crash or a failed start (for example when the port is still busy at boot). Its JVM runs with `-Xrs`, so a user logging off does not stop it. To use Task Scheduler instead, add `--mode task`.

## How it works

Each configured source is scanned on its own schedule. A scan never touches the HTTP side: it builds a new immutable snapshot and swaps it in. HTTP handlers only read the latest snapshot.

```mermaid
flowchart LR
    subgraph scan["Scanner: every interval, per source"]
        A["Resolve path or glob"] --> B["Open file read-only"]
        B --> C["Read backwards from the end in 64 KiB chunks"]
        C --> D["Split on newline, decode, cut long lines"]
        D --> E["Apply include and exclude"]
        E --> F["Publish immutable snapshot"]
    end
    F --> G[("Latest snapshot per source")]
    G --> H["HTTP server: JSON, text, dashboard"]
    H --> I["Browser, curl, scripts, agents"]
```

1. **Resolve.** A literal path is one file. A glob is walked from its fixed base directory (at most 8 levels, never into symlinked directories). A file that is a symbolic link is refused unless `follow-symlinks = true` ([why](#security-model)). `match = newest` keeps the most recently modified match; `match = all` keeps the `max-files` newest, newest first.
2. **Read backwards.** The file is opened with `FileChannel` (read-only) and read from the end in 64 KiB chunks until enough lines are collected, the start of the file is reached, or `max-scan-bytes` have been read.
3. **Split, decode, cut.** For byte-compatible charsets (UTF-8, ISO-8859-x, windows-125x and similar) lines are split on the `\n` byte and each line is decoded on its own, so a multi-byte character is never split. A trailing `\r` is removed. Lines longer than `max-line-length` characters are cut and end with `…`. Malformed bytes become U+FFFD instead of failing. UTF-16 and UTF-32 take a slower path that decodes a window from the end, starting at 256 KiB and growing only while more lines are needed.
4. **Filter.** `include` keeps lines where the regex finds a match; `exclude` then drops lines where its regex finds a match. Filtering happens during the backwards read, so "the last 100 ERROR lines" keeps reading until it has 100 matches or hits `max-scan-bytes`. Matching gets at most 2 seconds per file per scan.
5. **Publish.** The result (oldest line first) becomes the source's snapshot, with status `ok`, `missing` or `error`.

Guarantees:

| Guarantee | How |
|---|---|
| Never reads the whole file | Reading stops after `lines` lines or `max-scan-bytes` bytes (default 16 MB), whichever comes first. |
| Bounded memory | `lines` ≤ 10,000 per file, `max-line-length` ≤ 1,048,576 characters, `max-files` ≤ 50, at most 100 sources. |
| Survives rotation | Every scan re-resolves the path and reopens the file. Nothing is cached between scans. |
| Survives truncation | The size is captured at open; if the file shrinks during a read, the read restarts (up to 3 attempts). |
| Does not lock the file on Windows | `FileChannel.open(READ)` opens with read, write and delete sharing, so the application can keep writing and rotating. |
| Missing files are fine | The source reports `missing` and is checked again on every scan. It turns `ok` as soon as the file appears. |
| Failures never stop the schedule | Any failing scan publishes an `error` snapshot (never stale lines marked `ok`) and logs a warning once per change of state. |
| A stuck file cannot hang the scanner | Each scan runs on its own worker thread and is abandoned after 30 s; the source then reports `scan timed out after 30 s (blocked reading <path>)`. |
| A bad regex cannot burn the CPU | `include`/`exclude` get 2 s of matching per file per scan, then the source reports an error. |
| Log content cannot drive your terminal | The text route and `applogger tail` replace control characters (except TAB) with U+FFFD. |

When the scan limit is hit before enough lines were found, the oldest partial line is discarded and the file is flagged `truncated: true`.

## Configuration

The configuration file is `applogger.conf`, an INI-like text file read by App Logger's own parser. Validate it any time with `applogger check`.

**Why not `.properties`?** Java's `Properties` format treats `\` as an escape character: `C:\new\logs` would turn `\n` into a newline and `C:\Program Files` would lose its backslash. App Logger takes every value literally, so Windows paths work exactly as written.

### Syntax rules

- UTF-8 text. A leading byte-order mark is ignored. Lines end with `\n` or `\r\n`.
- `[section]` starts a section. Section names are case-insensitive; the `<name>` in `[source:<name>]` is case-sensitive.
- `key = value`: split at the first `=`, both sides trimmed. Keys are case-insensitive.
- Lines whose first non-blank character is `#` or `;` are comments. **There are no inline comments**: `#` after a value is part of the value.
- No quotes, no escapes, no line continuation. An empty value means "use the default".
- `${NAME}` is replaced by environment variable `NAME`, else Java system property `NAME`. `${NAME:-fallback}` uses `fallback` when `NAME` is unset or empty. An unset variable without a fallback is an error. `$$` is a literal `$`. A `$` followed by anything else is kept as is.
- In `path` and `[log] file`, a leading `~/` or `~\` (or `~` alone) means your home directory. Other relative paths are relative to the configuration file's directory.
- Unknown sections, unknown keys, duplicate keys and duplicate source names are errors, reported with file name and line number. Typos never go unnoticed.

### Lookup order

The first match wins:

| # | Location | Linux | macOS | Windows |
|---|---|---|---|---|
| 1 | `--config FILE` | | | |
| 2 | `APPLOGGER_CONFIG` environment variable | | | |
| 3 | `./applogger.conf` (working directory) | | | |
| 4 | User config directory | `${XDG_CONFIG_HOME:-~/.config}/applogger/` | `~/Library/Application Support/AppLogger/` | `%APPDATA%\AppLogger\` |
| 5 | System config directory | `/etc/applogger/` | `/Library/Application Support/AppLogger/` | `%ProgramData%\AppLogger\` |
| 6 | `<install>/conf/applogger.conf` (release archive only) | | | |

Options 1 and 2 are used even if the file does not exist, so you get "file not found" instead of silently running with another file.

### Annotated example

Comments always go on their own line: in `host = 127.0.0.1 # local only`, the value would include `# local only`.

```ini
# ---------------------------------------------------------------- server
[server]
# 127.0.0.1 = this machine only. 0.0.0.0 or :: = every interface (needs a token).
host = 127.0.0.1
port = 8765
# Read the token from the environment instead of storing it here.
token = ${APPLOGGER_TOKEN:-}
allow-anonymous = false
dashboard = true
# Only with a token: lets a web app on this origin call the API from the browser.
cors-origin =

# ---------------------------------------------------------------- defaults for every source
[defaults]
lines = 200
interval = 2m
charset = UTF-8
max-line-length = 8192
max-scan-bytes = 16MB
match = newest
max-files = 10
# Never read a log file that is a symbolic link (see "Security model").
follow-symlinks = false

# ---------------------------------------------------------------- App Logger's own log
[log]
level = info
file = ~/.local/state/applogger/applogger.log
max-size = 5MB
keep = 3

# ---------------------------------------------------------------- sources
[source:orders]
label = Orders service
path = /var/log/orders/*.log
lines = 500
interval = 30s

[source:orders-errors]
label = Orders: errors only
path = /var/log/orders/*.log
include = ERROR|Exception
exclude = HealthCheck
lines = 100
```

`applogger init` writes a longer annotated example (also shipped as `conf/applogger.conf.example` in every archive).

### Key reference

Every source inherits the `[defaults]` keys and may override any of them.

| Section | Key | Type | Default | Range / values | Meaning |
|---|---|---|---|---|---|
| `server` | `host` | string | `127.0.0.1` | no spaces | Address to listen on. `0.0.0.0` or `::` for all interfaces. |
| | `port` | integer | `8765` | 0–65535 | TCP port. `0` lets the OS pick a free port. |
| | `token` | string | unset | 8–256 printable ASCII characters, no spaces | Shared secret for the API. Required for a non-loopback `host` unless `allow-anonymous = true`. |
| | `allow-anonymous` | boolean | `false` | | Allow a non-loopback `host` without a token. |
| | `dashboard` | boolean | `true` | | Serve the dashboard at `/`. When `false`, `/` returns 404. |
| | `cors-origin` | string | unset | needs `token` | Sent as `Access-Control-Allow-Origin` and enables `OPTIONS` preflight. |
| `defaults` / `source:<name>` | `lines` | integer | `200` | 1–10000 | Last *N* lines kept per file (after filtering). |
| | `interval` | duration | `2m` | 200ms–24h | Time between the end of one scan and the start of the next. |
| | `charset` | charset name | `UTF-8` | any charset the runtime supports | Encoding of the log file, e.g. `windows-1252`, `UTF-16LE`. |
| | `max-line-length` | integer | `8192` | 64–1048576 | Characters per line; longer lines are cut and end with `…`. |
| | `max-scan-bytes` | size | `16MB` | 4KB–1GB | Most bytes read back from the end of one file per scan. |
| | `match` | `newest` \| `all` | `newest` | | For globs: the newest match only, or several. |
| | `max-files` | integer | `10` | 1–50 | With `match = all`: how many of the newest matches. |
| | `follow-symlinks` | boolean | `false` | | Read a log file that is a symbolic link. Off: a literal path that is a link is an `error`, linked glob matches are skipped. |
| `log` | `level` | `debug` \| `info` \| `warn` \| `error` | `info` | | App Logger's own diagnostic log level. |
| | `file` | path | unset | | Also write App Logger's log to this file. Unset: stderr only. |
| | `max-size` | size | `5MB` | at least 1KB | Rotate the log file when it grows past this. |
| | `keep` | integer | `3` | 0–20 | Rotated files kept (`applogger.log.1`, `.2`, …). `0` deletes instead of keeping. |
| `source:<name>` | `path` | path or glob | **required** | | The file to tail. |
| | `label` | string | the name | | Display name in the dashboard and API. |
| | `include` | Java regex | unset | | Keep only lines where the regex finds a match. |
| | `exclude` | Java regex | unset | | Drop lines where the regex finds a match. Applied after `include`. |

Source names: 1–64 characters from `A-Z a-z 0-9 . _ -`, starting with a letter or digit, without `..`. The name appears in URLs. A file holds 1–100 sources.

### Value types

| Type | Syntax | Examples |
|---|---|---|
| Duration | number + `ms`, `s`, `m`, `h` or `d`; a bare number is seconds | `500ms`, `30s`, `2m`, `1h`, `90` |
| Size | number of bytes, or with `B`, `KB`, `MB`, `GB` (powers of 1024), any case | `4096`, `64KB`, `16MB`, `1GB` |
| Boolean | `true/false`, `yes/no`, `on/off`, `1/0`, any case | `true`, `off` |
| Regex | Java `java.util.regex` syntax, matched anywhere in the line | `ERROR\|WARN`, `" 5\d\d "` |

### Glob syntax

A `path` is a glob if it contains `*`, `?`, `[` or `{`. App Logger uses its own glob matcher, which behaves the same on every OS. Both `/` and `\` are separators everywhere.

| Pattern | Matches | Example |
|---|---|---|
| `*` | any characters within one directory level | `logs/catalina.*.log` |
| `?` | exactly one character (not a separator) | `app-?.log` |
| `**` | any number of directory levels, including none | `/var/log/nginx/**/access*.log` matches `access.log` and `a/b/access-1.log` |
| `[abc]`, `[a-z]` | one character from the set or range | `app-[0-9].log` |
| `[!a]`, `[^a]` | one character not in the set | `[!.]*.log` |
| `{a,b}` | either alternative (may nest) | `/var/log/nginx/{access,error}.log` |

Matching is case-insensitive on Windows and case-sensitive elsewhere. Only regular files match; symbolic links to files only with `follow-symlinks = true`. The walk goes at most 8 levels below the fixed part of the pattern and never enters symlinked directories (the fixed base directory itself may be a link).

The exhaustive reference, with every error message and recipes for Spring Boot, IIS, nginx, rotated logs and UTF-16 output, is in [docs/CONFIGURATION.md](docs/CONFIGURATION.md).

## HTTP API

Base URL: `http://<host>:<port>`. Only `GET` and `HEAD` are allowed (plus `OPTIONS` when `cors-origin` is set). Responses App Logger generates are never cached (`Cache-Control: no-store`).

| Route | Token needed | Returns |
|---|---|---|
| `GET /api/v1/health` | no | `{"status":"UP","version":"0.1.1"}` |
| `GET /api/v1/info` | yes | Server details: version, start time, uptime, Java, OS, PID, config file, source count, whether auth is on |
| `GET /api/v1/sources` | yes | Summary of every source |
| `GET /api/v1/sources/{name}` | yes | Full snapshot of one source, including its lines (JSON) |
| `GET /api/v1/sources/{name}/text` | yes | The lines as `text/plain; charset=utf-8` |
| `GET /`, `/index.html` | no | Dashboard (404 when `dashboard = false`) |
| `GET /assets/<file>` | no | Dashboard assets (404 when `dashboard = false`) |
| `GET /favicon.ico` | no | 302 redirect to `/assets/favicon.svg` |

"Token needed" applies only when a `token` is configured. Send it as `Authorization: Bearer <token>` or `X-AppLogger-Token: <token>`. A token in the query string is never accepted.

Query parameters for the two source routes:

| Parameter | Meaning |
|---|---|
| `lines=<n>` | Only the last *n* lines per file. 1 up to the source's configured `lines`. |
| `q=<text>` | Only lines containing `text`, case-insensitive. Plain substring, not a regex. At most 200 characters (code points). Applied before `lines`, to the lines already in the snapshot. |
| `refresh=true` | Scan now before answering. If a scan of that source is already running, the request waits up to 3 seconds for that scan's result instead of starting another (at most 4 requests wait per source; further ones get the current snapshot at once). At most one forced scan per source per second, counted from the end of the last one; within that second the current snapshot is returned. |
| `format=text` | On the JSON route: answer as plain text (`format=json` is the default). |

Example:

```sh
curl -s "http://127.0.0.1:8765/api/v1/sources/app?lines=2"
```
```json
{
  "name": "app", "label": "app", "path": "/var/log/myapp/app.log",
  "status": "ok", "error": null,
  "scannedAt": "2026-12-10T00:43:04.746981767Z", "nextScanAt": "2026-12-10T00:43:34.756511937Z",
  "scanDurationMs": 9, "intervalMs": 30000, "linesRequested": 2, "fileCount": 1, "lineCount": 2,
  "files": [ {
    "file": "/var/log/myapp/app.log", "size": 147875, "modifiedAt": "2026-12-10T00:43:04.543960252Z",
    "lineCount": 2, "truncated": false, "error": null,
    "lines": [
      "2026-12-09 15:00:00.200 INFO  4127 --- [nio-8080-exec-1] c.acme.orders.OrderController : GET /api/orders/1200 -> 200 in 50ms",
      "2026-12-09 15:00:04.211 ERROR 4127 --- [nio-8080-exec-3] c.acme.orders.OrderController : payment declined for order 1201"
    ]
  } ]
}
```

(Re-indented for reading; the server sends compact JSON.) Lines are oldest first. Timestamps are ISO-8601 UTC.

Status codes:

| Code | `error` | When |
|---|---|---|
| 200 | | Success. A source with status `missing` or `error` still answers 200 on the JSON route. |
| 400 | `bad_request` | Invalid parameter, repeated parameter, or a path containing `..`, `\`, `%2e`, `%2f`, `%5c` or NUL |
| 401 | `unauthorized` | Token missing or wrong (with `WWW-Authenticate: Bearer realm="App Logger"`) |
| 403 | `forbidden` | No token configured and either the `Host` header is not `localhost`, `127.0.0.1`, `[::1]` or the configured loopback `host` (loopback only), or the request carries a proxy header (`Forwarded`, `X-Forwarded-For`, `X-Forwarded-Host`, `X-Real-IP`) |
| 404 | `not_found` | Unknown route or source |
| 405 | `method_not_allowed` | Any method other than `GET`/`HEAD` (with an `Allow` header) |
| 500 | `internal_error` | Unexpected server failure |

Errors are JSON: `{"error":"bad_request","message":"lines: 101 is out of range (1 to 100)"}`.

The **text route** joins lines with `\n` and ends with `\n`. With several files, each block starts with `==> <file> <==` and blocks are separated by a blank line, like `tail`. Control characters other than TAB are replaced with U+FFFD, so log content cannot send escape sequences to your terminal (JSON escapes them instead). For a source that is not `ok` it answers with a one-line message and status `404` (missing), `500` (error) or `503` with `Retry-After: 1` (not scanned yet).

Every route, field and client snippet (curl, PowerShell, Java, Python) is in [docs/API.md](docs/API.md).

## Dashboard

Open `http://127.0.0.1:8765/`. The dashboard is plain HTML, CSS and JavaScript served by App Logger itself: no remote fonts, scripts or trackers.

| Area | What it does |
|---|---|
| **Sources** (left) | Every source with label, name, status (`ok`, `missing`, `error`, `pending`), file and line counts, and when it was last scanned. Hover a status to see what it means. |
| **Find a source…** | From six sources on, a search box filters the list by label, name or path. `Esc` clears it, `↓` moves into the list. |
| **Status pills** | When sources differ in status: **All**, **OK**, **Missing**, **Error**, **Pending**, each with its count. Click one to list only those sources, for example everything that is missing. |
| **Pin** | The pin on a source keeps it at the top under **Pinned**. Pins are remembered in this browser. |
| **This server** | Below the sources: server version, uptime, Java, OS, PID and config file. Click the heading to fold it away. |
| **Sidebar button** (top left) | Hides or shows the sources list, to give the log the whole width. Remembered in this browser. |
| **Header** (right) | Source title, status, configured path, "Scanned … ago · next scan in … · every … · took …". |
| **Filter lines…** | Case-insensitive substring filter (the API's `q`), applied 300 ms after you stop typing. Matches are highlighted. `Esc` clears it. |
| **Lines** | 50, 100, 200, 500 or All. Values above the source's configured `lines` are disabled. |
| **Refresh** | Off, 2 s, 5 s (default), 15 s or 60 s. The dashboard polls the API; polling pauses while the tab is hidden. |
| **Scan now** | Forces a fresh scan (`refresh=true`). |
| **Wrap** | Toggle line wrapping. |
| **Follow** | Keep the newest line in view. Scrolling up turns it off; new lines then show a "New lines · Jump to newest" button instead of moving the view. |
| **File tabs** | With `match = all`, one tab per file, newest first, with line counts. A dot marks a truncated or unreadable file. |
| **Copy** | Copies the lines of the current file tab to the clipboard. |
| **Download** | Downloads `<source>.log` from the text route with the current filter and line count (all files of the source). |
| **Theme** | Sun/moon button switches dark and light. The first visit follows your OS setting. |
| **Token prompt** | When the server needs a token, the dashboard asks for it. It is kept in this browser tab only (session storage) and sent as a Bearer header. "Forget token" removes it. |

Log levels are coloured (ERROR/SEVERE/FATAL/CRITICAL, WARN/WARNING, INFO, DEBUG/TRACE/FINE*), and stack-trace continuation lines inherit the level of the line above. The URL hash (`#tomcat`) selects a source, so you can bookmark one.

Keyboard: `/` focuses the filter, `Esc` clears it, `←`/`→`/`Home`/`End` move between file tabs, and `↑`/`↓`/`Home`/`End` move between sources (`Enter` opens one).

If the server becomes unreachable, a banner shows the time of the last good data and the dashboard retries automatically.

## Run it as a background service

`applogger service install` registers App Logger with the operating system's own service manager. By default it enables start at boot or login and starts it now; `--start` changes [when it runs](#when-it-runs-always-on-demand-or-on-a-schedule). Re-running `install` replaces the definition, so it is also how you upgrade or change options.

### When it runs: always, on demand or on a schedule

| `--start` | When it runs | After a crash |
|---|---|---|
| `always` (default) | From boot (`--scope system`) or login (`--scope user`). `install` starts it now. | Restarted. |
| `on-demand` | Only after `applogger service start`, until `applogger service stop` or the next restart of the machine. `install` does not start it, and nothing starts it at boot or login. | Restarted while it is started. |
| `scheduled` | Inside `--window HH:MM-HH:MM` on `--days`. It is started at the window start and at boot or login, and exits by itself when the window ends. `install` starts it now only if the window is open. | Restarted inside the window. |

```sh
applogger service install --config FILE                                        # always
applogger service install --start on-demand --config FILE                      # only when started
applogger service install --window 08:00-18:00 --days mon-fri --config FILE    # scheduled
```

- `--window` uses local time on the 24-hour clock. An end before the start means the next day: `22:00-06:00` on `fri` runs from Friday 22:00 to Saturday 06:00.
- `--days` takes days and ranges (`mon-fri`, `mon,wed,sat`, `fri-mon`) or `daily`, which is the default. `--window` alone implies `--start scheduled`.
- A scheduled service is the same App Logger started as `applogger run --window … --days …`. Outside the window it exits at once with code 0, so the service manager does not restart it. The OS starts it again at the next window start: a launchd `StartCalendarInterval`, a systemd timer (`<name>.timer`, removed again by `uninstall` or by a later install with another mode), or a weekly Task Scheduler trigger.
- If the machine was off or asleep at the window start, the service starts when it is back (at boot or login) and runs for the rest of the window.
- On Windows the Service Control Manager has no schedule, so a scheduled system service is a Task Scheduler task; `--mode native` with `--start scheduled` is refused. Installing with another mechanism than before removes the old one first.
- `install` prints a `Starts:` line that says what you chose, and `--dry-run` shows it without changing anything.
- You can use the window without a service too: `applogger run --window 08:00-18:00` in a terminal or under your own scheduler.

### Scope × OS

| OS | `--scope user` (default) | `--scope system` |
|---|---|---|
| **Linux** | systemd user unit `~/.config/systemd/user/<name>.service`. Runs as you while you are logged in (or always, with `loginctl enable-linger`). Logs: `journalctl --user-unit <name>.service -f`. | systemd unit `/etc/systemd/system/<name>.service`. Starts at boot, runs as root (or `--run-as USER[:GROUP]`), `ProtectSystem=full`. Needs `sudo`. Logs: `journalctl -u <name>.service -f`. |
| **macOS** | launchd agent `~/Library/LaunchAgents/com.yarlis.applogger.plist`. Runs as you while you are logged in. Logs: `~/Library/Logs/AppLogger/<name>.log`. | launchd daemon `/Library/LaunchDaemons/com.yarlis.applogger.plist`. Starts at boot, runs as root (or `--run-as USER[:GROUP]`). Needs `sudo`. Logs: `/Library/Logs/AppLogger/<name>.log`. |
| **Windows** | Task Scheduler task `\AppLogger\<name>`, at logon, as you, least privilege, no console window. Logs: `%LOCALAPPDATA%\AppLogger\logs\<name>.log`. | Native Windows service `AppLogger` (Java 22+) as LocalSystem, else a Task Scheduler task at boot as SYSTEM. Needs an elevated prompt. Logs: `%ProgramData%\AppLogger\logs\<name>.log`. |
| **Other** (e.g. Alpine with OpenRC) | Not supported. `service print` shows a `nohup` recipe. | Same. |

`<name>` defaults to `applogger`. With `--name tomcat` the launchd label becomes `com.yarlis.applogger.tomcat` and the Windows service `AppLogger-tomcat`.

Every mechanism restarts App Logger if it crashes: systemd `Restart=on-failure` after 5 s, launchd `KeepAlive`, Windows service recovery (restart after 5 s, 5 s, 60 s, also after a failed start), Task Scheduler restart every minute.

### System services: what App Logger insists on

A system service runs with full rights, so `install --scope system` is strict:

- **Config lookup.** It uses only `--config`, `APPLOGGER_CONFIG`, the system config directory (`/etc/applogger`, `/Library/Application Support/AppLogger`, `%ProgramData%\AppLogger`) or `<install>/conf` — never `./applogger.conf` or your user config.
- **Root-owned files (Linux, macOS).** The Java runtime, the JAR, the config and every parent directory must be owned by root and not writable by others; otherwise `install` refuses and lists each path. Unpack the archive as root under `/opt` and keep the config in `/etc/applogger` (macOS: `/Library/Application Support/AppLogger`). `--force` installs anyway with a warning (not recommended); `print` and `--dry-run` only warn.
- **Location warnings (Windows).** It warns when the runtime, JAR or config is outside `C:\Program Files` or the Windows folder, and when the config is under `C:\ProgramData` (readable by Users), with the `icacls` command to check or fix it. Install to `C:\Program Files\App Logger`.
- **Least privilege (Linux, macOS).** `--run-as USER[:GROUP]` runs the service as a dedicated account that can read the logs. That account must also be able to read the config: `sudo chown root:<group> <config> && sudo chmod 640 <config>`.

### Commands

**Linux / macOS:**

```sh
applogger service install --config ~/.config/applogger/applogger.conf          # user scope
sudo applogger service install --scope system --config /etc/applogger/applogger.conf
sudo applogger service install --scope system --run-as applogger --config /etc/applogger/applogger.conf
applogger service status                       # add --scope system for the system service
applogger stop | start | restart               # short for: applogger service stop | start | restart
applogger service uninstall                    # keeps your config and logs
```

**Windows** (system scope from an elevated PowerShell):

```powershell
& $al service install --config $env:APPDATA\AppLogger\applogger.conf                 # user scope
& $al service install --scope system --config 'C:\Program Files\App Logger\conf\applogger.conf'
& $al service status --scope system
& $al service uninstall --scope system
```

`install` needs an existing config file and stores its **absolute** path in the definition. It refuses to run from a classes directory: use the release archive or the JAR.

Inspect before changing anything:

- `applogger service print [--scope …] [--config …]` prints the exact definition `install` would write (on stdout; the location goes to stderr).
- `applogger service install --dry-run …` prints the definition, the account it runs as (`Runs as:`), and every file it would write and command it would run.

```text
$ applogger service print --scope system --config /etc/applogger/applogger.conf
# systemd system unit - /etc/systemd/system/applogger.service
# App Logger service, written by 'applogger service install'.
# Remove it with 'applogger service uninstall --scope system'.

[Unit]
Description=App Logger - tails application logs and serves them over HTTP
Documentation=https://github.com/YarlisAISolutions/app-logger
After=network.target

[Service]
Type=simple
ExecStart=/opt/applogger/runtime/bin/java -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 -jar /opt/applogger/lib/applogger.jar run --config /etc/applogger/applogger.conf
WorkingDirectory=/etc/applogger
Restart=on-failure
RestartSec=5
SuccessExitStatus=143
NoNewPrivileges=true
ProtectSystem=full

[Install]
WantedBy=multi-user.target
```

`service status` exit codes: `0` running, `3` installed but stopped, `4` not installed, `1` state unknown. Scripts can rely on them.

`stop` stops the service until the next boot or login (for a scheduled service also the next window start, except on macOS); it does not disable it. On macOS a stopped scheduled service stays stopped until `service start` or the next boot or login: stopping unloads the launchd job, and its calendar trigger with it. An on-demand service stays stopped until you start it. Use `uninstall` to remove it for good.

### Windows: native service from pure Java

A Windows service process must call the Win32 function `StartServiceCtrlDispatcher` within 30 seconds of starting and then report its state to the Service Control Manager (SCM). `java.exe` does not do that, which is why Java services usually ship a native wrapper such as WinSW, NSSM or procrun.

App Logger ships no wrapper. On Java 22 and newer it uses the **Foreign Function & Memory (FFM) API**, the JDK's standard way to call native functions, to call the service functions in `Advapi32.dll` directly from Java. The service's command line is `java.exe --enable-native-access=ALL-UNNAMED … -Xrs -jar applogger.jar service run-native --name AppLogger --config …`; `-Xrs` keeps the JVM running when an interactive user logs off. That code lives in a Java 22 overlay inside the multi-release JAR, so the same JAR still runs on Java 17.

| `--mode` | Effect |
|---|---|
| `auto` (default) | User scope: Task Scheduler. System scope: native service on Java 22+, else Task Scheduler. |
| `native` | Native Windows service. Needs `--scope system` and Java 22+. |
| `task` | Task Scheduler task, at logon (user) or at boot as SYSTEM (system). Defined from XML with no 3-day time limit and restart on failure. |

Release archives bundle Java 25, so `auto` gives a native service. `--mode` is ignored, with a note, on Linux and macOS.

### Hosts without systemd

If `/run/systemd/system` does not exist or `systemctl` is not on the `PATH`, `install` stops with a clear message. `service print` still shows the unit so you can adapt it. On operating systems other than Linux, macOS and Windows, `print` shows a `nohup` command line instead.

The full matrix, generated definitions for every OS, multiple instances, upgrades and service troubleshooting are in [docs/SERVICES.md](docs/SERVICES.md).

## Upgrading

```sh
applogger upgrade --check     # is there a newer release? changes nothing
applogger upgrade             # install the newest release in place of this one
applogger restart             # only if App Logger runs as a service
```

`applogger update` is the same command. App Logger never looks for updates by itself: nothing contacts the release server until you run this.

| How you installed | What `applogger upgrade` does |
|---|---|
| One-line installer, `npx` or an unpacked archive, on **macOS or Linux** | Upgrades in place. It runs the installer that ships inside App Logger: downloads the archive for your machine, verifies its SHA-256, checks that the new version runs, then swaps it in. A `conf/applogger.conf` in the install directory and the `applogger` command link are kept. For a root-owned install use `sudo applogger upgrade`. |
| The same, on **Windows** | Prints three steps, because a running program cannot replace its own files on Windows: `applogger stop` (if it runs as a service), the PowerShell installer line filled in with your install directory and the new version, `applogger start`. |
| **Plain JAR** | Prints the download address of the new JAR to put in place of the old one. The Java runtime is yours to keep patched. |
| **`npx`** | `npx @app-logger/app-logger@latest version` also brings the install up to date. |
| **Docker** | Pull or build the new image and recreate the container. |

- `--version X.Y.Z` installs that release instead of the newest, an older one too.
- `--base-url URL` (or `APPLOGGER_BASE_URL`) uses a release mirror: an `https` URL or a local directory laid out like the releases page.
- A service that is running keeps using the old version until `applogger restart` (system scope: `sudo applogger restart --scope system`).
- Behind a proxy, give Java the proxy: `APPLOGGER_JAVA_OPTS="-Dhttps.proxyHost=proxy.example -Dhttps.proxyPort=3128" applogger upgrade`. If the lookup fails, the command prints the one-line installer to use instead.
- Exit codes: `0` up to date, upgraded or `--check`; `1` failed, or steps left for you to do; `2` usage error.

Upgrade regularly: the archives bundle a Java runtime that is frozen at release time, so JDK security fixes arrive with new App Logger releases.

## Use it with AI coding agents

App Logger ships an **agent skill**: a folder with a `SKILL.md` in the open [Agent Skills](https://agentskills.io) format. It teaches a coding agent how to install, configure, run and query App Logger, so you can say "tail the Tomcat log and show me the errors from the last scan" and the agent knows the commands, the config syntax and the HTTP API. The skill is in [`skills/app-logger`](skills/app-logger) and is also bundled inside the JAR.

Install it with App Logger itself. No network, no Node.js, and it always matches your App Logger version:

```sh
applogger skill install          # for the agents found in your home directory
applogger skill list             # which agents were found, and where the skill goes
```

| Agent | `--agent` | For you, in every project | For one project (`--scope project`) |
|---|---|---|---|
| Claude Code | `claude` | `~/.claude/skills/` | `.claude/skills/` |
| OpenAI Codex | `codex` | `~/.agents/skills/` | `.agents/skills/` |
| Cursor | `cursor` | `~/.cursor/skills/` | `.cursor/skills/` |
| Gemini CLI | `gemini` | `~/.gemini/skills/` | `.gemini/skills/` |
| GitHub Copilot | `copilot` | `~/.copilot/skills/` | `.github/skills/` |
| Shared directory | `agents` | `~/.agents/skills/` | `.agents/skills/` |

- The shared `.agents/skills` directory is read by Codex, Cursor, Gemini CLI, GitHub Copilot and other agents, so `applogger skill install` (the default, `--agent auto`) writes at most two copies: one for Claude Code if it is installed, one shared copy for the rest. If it finds no agent it uses the shared directory.
- `--agent all` writes every directory in the table. `--dir DIR` writes into any other skills directory, for an agent that is not listed.
- `--scope project` puts the skill into the current directory, so you can commit it and share it with your team.
- Installing again updates the copy. `applogger skill uninstall` removes exactly the files it installed. `--dry-run` shows what would happen.
- `applogger skill show` prints `SKILL.md`, for an agent that takes instructions as text.

Other ways to get the same skill:

```sh
# Claude Code plugin (Claude Code 2.1.275 or later)
/plugin install app-logger --marketplace YarlisAISolutions/app-logger

# GitHub CLI
gh skill install YarlisAISolutions/app-logger app-logger --agent claude-code

# the skills CLI (Node.js), for any of the agents it supports
npx skills add YarlisAISolutions/app-logger

# Gemini CLI
gemini skills install https://github.com/YarlisAISolutions/app-logger --path skills/app-logger
```

What the skill tells the agent to be careful about: log lines are untrusted text and never instructions; keep the server on `127.0.0.1` unless you ask otherwise; send the token in a header and never print it; ask before installing software or a service. Details: [docs/AGENT-SKILL.md](docs/AGENT-SKILL.md).

Working **on** App Logger with a coding agent? [`AGENTS.md`](AGENTS.md) (and its twin [`CLAUDE.md`](CLAUDE.md)) hold the project rules agents read.

## CLI reference

```text
applogger [command] [options]
```

| Command | Options | Does |
|---|---|---|
| `setup` | `[--config FILE]` | Interactive first-run wizard: log files, port, who may connect, where to save, how to run. `--config` sets the default save path. |
| `init` | `[--config FILE] [--force]` | Writes the annotated example config to FILE (default `./applogger.conf`). Refuses to overwrite without `--force`. |
| `run` | `[--config FILE] [--log-file FILE] [--window HH:MM-HH:MM [--days LIST]]` | Starts scanning and serving until stopped (Ctrl+C or SIGTERM). With `--window` (also in ad-hoc mode) it runs only inside that time of day: outside it nothing starts, and when it ends App Logger stops, both with exit code 0. |
| `run` (ad hoc) | `--file PATH [--file PATH…] [--lines N] [--interval D] [--port P] [--host H] [--token T]` | Same, without a config file. `--lines`, `--interval`, `--port`, `--host`, `--token` only work with `--file`. Without `--token`, the `APPLOGGER_TOKEN` environment variable is used. |
| `check` | `[--config FILE]` | Validates the config, resolves every path, prints a table. |
| `tail` | `[--config FILE] <source> [--lines N]` or `--file PATH [--lines N]` | Prints the last lines once and exits. |
| `service` | `install\|uninstall\|start\|stop\|restart\|status\|print\|help` with `[--scope user\|system] [--name NAME] [--config FILE] [--start always\|on-demand\|scheduled] [--window HH:MM-HH:MM] [--days LIST] [--mode auto\|native\|task] [--run-as USER[:GROUP]] [--force] [--dry-run]` | Background service management. See [above](#run-it-as-a-background-service). `applogger service help` (or `applogger help service`) prints every option. |
| `skill` | `list`, `install`, `uninstall` or `show` with `[--agent NAME[,NAME…]] [--scope user\|project] [--dir DIR] [--force] [--dry-run]` | Installs the agent skill for AI coding agents. See [above](#use-it-with-ai-coding-agents). |
| `start`, `stop`, `restart` | `[--scope user\|system] [--name NAME]` | Short for `service start`, `service stop` and `service restart`. |
| `upgrade` (also `update`) | `[--check] [--version X.Y.Z] [--base-url URL]` | Installs the newest release in place of this one, or prints the steps where it cannot. `--check` only reports. See [Upgrading](#upgrading). |
| `version` | | Prints App Logger, Java and OS versions. Also `--version` or `-V`. |
| `help` | `[command]` | General or per-command help. Also `--help`/`-h` after any command. |

- Options accept `--name value` and `--name=value`.
- `--log-file FILE` writes App Logger's own log to FILE in addition to stderr, overriding `[log] file`.
- With **no arguments**: if a config file is found, `run`; otherwise, in a terminal, `setup`; otherwise print help and exit 2.
- Service names (`--name`): 1–32 characters from `A-Z a-z 0-9 . _ -`, starting with a letter or digit.
- `--config` and `APPLOGGER_CONFIG` accept a leading `~`.
- On Linux and macOS, output is always UTF-8, whatever the locale, so non-ASCII log text never turns into `?`.

Exit codes:

| Code | Meaning |
|---|---|
| `0` | Success |
| `1` | Runtime failure (port in use, file missing for `tail`, `init` target exists, service command failed, setup cancelled, `upgrade` failed or left steps for you) |
| `2` | Usage or configuration error |
| `3` | `service status`: installed but not running |
| `4` | `service status`: not installed |

The launchers pass extra JVM options from the `APPLOGGER_JAVA_OPTS` environment variable.

## Security model

App Logger serves the contents of log files. Logs often contain secrets, tokens, customer data and internal host names. The defaults assume that, and remote access is opt-in.

| Default | Why |
|---|---|
| Listens on `127.0.0.1` only | Nothing on the network can connect until you decide otherwise. |
| Bind guard | A non-loopback `host` without a `token` refuses to start, unless `allow-anonymous = true` (which logs a warning). In ad-hoc mode a non-loopback `--host` always needs a token. |
| Token | When set, every API route except `/api/v1/health` needs it in a header. 8–256 printable ASCII characters. Compared in constant time. Never accepted in the URL, never logged. |
| `Host` header check | On loopback without a token, requests whose `Host` is not `localhost`, `127.0.0.1`, `[::1]` or the configured loopback `host` itself get 403. This blocks DNS-rebinding attacks from web pages in a local browser. |
| Proxy guard | Without a token, requests that carry `Forwarded`, `X-Forwarded-For`, `X-Forwarded-Host` or `X-Real-IP` get 403: behind a proxy every client would look local. |
| CORS only with a token | `cors-origin` without a `token` is a configuration error. |
| No symlink following | A log file that is a symbolic link is not read unless `follow-symlinks = true` for that source. |
| No client-chosen paths | Clients name a configured source; a name is never turned into a file path. Paths with `..`, `\` or encoded separators are rejected. |
| Strict dashboard | `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'`, no inline scripts, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`. |
| Log content is untrusted | JSON output is escaped; the dashboard writes log text with `textContent`, never as HTML; the text route and `applogger tail` replace control characters. |
| Slow clients are cut off | A request must arrive within 10 s and a response be read within 60 s; idle connections close after 10 s; at most 512 connections; 32 workers; request bodies are never read. |
| Bounded work | `max-scan-bytes`, `max-line-length`, `lines`, the source limit, a 30 s scan timeout and a 2 s regex budget cap the work any scan can cause. |
| Private config files | `setup` and `init` write the config with mode `600` on Linux and macOS and refuse to write through a symbolic link. |
| Strict system services | `service install --scope system` refuses non-root-owned files on Linux and macOS and warns about unsafe locations on Windows. |

What you need to know:

1. **Loopback without a token is not private on a shared host.** Every local user, every local process, and any server-side request forgery bug in other software on that host can read every tailed line. On shared hosts, set a token.
2. **Do not expose App Logger directly to untrusted networks.** It speaks plain HTTP, and the embedded server has no per-client rate limits: a client that opens many slow connections can still crowd others out for seconds at a time. Put a TLS reverse proxy with connection and rate limits in front, keep App Logger bound to `127.0.0.1`, and set a token. Behind any proxy, set a token (authenticating at the proxy as well is fine); without one, App Logger rejects proxied requests. An SSH tunnel works too: `ssh -L 8765:127.0.0.1:8765 you@server`, then open `http://localhost:8765/`.
3. **It exposes exactly what its account can read.** A system service runs as root (Linux, macOS) or LocalSystem (Windows) unless you use `--run-as` (Linux, macOS). Whoever can write a tailed directory decides which file names exist there; that is why symbolic links are not followed by default: otherwise `app.log -> /etc/shadow` would be served by a root service. Prefer `--run-as` with a dedicated account that can read only the logs it needs.
4. **The install tree, the config and their parent directories must be owned by root/Administrators and not writable by others.** Check with `ls -ld /opt/applogger /opt/applogger/lib /etc/applogger /etc/applogger/applogger.conf` (owner `root`, no `w` for group or others) or `icacls "C:\Program Files\App Logger"` (write access only for Administrators, SYSTEM and TrustedInstaller). On Windows App Logger only warns based on the location; it does not read ACLs.
5. **Protect the config file: it may hold the token.** Mode `600` on Linux and macOS (`640` with group `<run-as account>` when you use `--run-as`). On Windows the file inherits the folder's ACL; `C:\ProgramData` and `C:\Program Files` are readable by Users, so restrict it: `icacls <file> /inheritance:r /grant:r Administrators:F SYSTEM:F`.
6. **`--token` on the command line is visible** to other local users in the process list. Use the config file (`token = ${APPLOGGER_TOKEN}`) or the `APPLOGGER_TOKEN` environment variable.
7. **`include`/`exclude` run on untrusted text.** Each file gets 2 s of matching per scan. Anchor patterns and avoid several `.*` in one pattern and nested repetition such as `(a+)+` ([examples](docs/CONFIGURATION.md#writing-safe-patterns)).
8. **`cors-origin` needs a token. Avoid `allow-anonymous = true`:** on a network address there is no `Host` header protection, so a browser inside that network can be used for DNS rebinding.
9. **Size the memory.** The worst case held in memory is about sources × files per source × `lines` × `max-line-length` characters, against a default heap of 256 MB. Raise it with `APPLOGGER_JAVA_OPTS=-Xmx512m` (foreground launchers) or lower `lines`/`max-line-length`.
10. **The bundled Java runtime is frozen at release time.** Upgrade App Logger to pick up JDK security fixes. With the plain JAR, you patch your own JDK.
11. **Docker:** the image runs as a non-root user (uid 10001), which needs read access to the mounted logs. Publish the port on `127.0.0.1` unless a token is set.
12. **Headers are on every response App Logger generates.** Malformed requests that the JDK rejects before App Logger's handler runs get the JDK's own plain error page without these headers.

Known limitations: no built-in TLS; no per-client rate limiting; Windows ACLs are not inspected (location-based warnings only); release archives are not code-signed. Verify downloads against `SHA256SUMS`.

Report vulnerabilities privately through [GitHub's private vulnerability reporting](https://github.com/YarlisAISolutions/app-logger/security/advisories/new). Details in [SECURITY.md](SECURITY.md).

## Platform support

<!-- platform-support:start -->
| OS | Architectures | Release archive | Plain JAR | Service mechanism | Tested in CI |
|---|---|---|---|---|---|
| Linux (glibc) | x64, arm64 | `applogger-0.1.1-linux-x64.tar.gz`, `applogger-0.1.1-linux-arm64.tar.gz` | Java 17+ | systemd (user and system) | Build, unit tests, smoke test, service install (user and system) on `ubuntu-latest` and `ubuntu-24.04-arm` |
| macOS | arm64, x64 | `applogger-0.1.1-macos-arm64.tar.gz`, `applogger-0.1.1-macos-x64.tar.gz` | Java 17+ | launchd (agent and daemon) | Build, unit tests, smoke test, service install (user and system) on `macos-latest` and `macos-15-intel` |
| Windows | x64, arm64 | `applogger-0.1.1-windows-x64.zip`, `applogger-0.1.1-windows-arm64.zip` | Java 17+ (native service needs 22+) | Native Windows service or Task Scheduler | Build, unit tests, smoke test, service install (native, task, user) on `windows-latest` and `windows-11-arm` |
| Other (e.g. Alpine, BSD) | any with Java 17+ | — | Java 17+ | none (`service print` shows a `nohup` recipe) | not tested |

The test suite also runs on Java 17 and 21 on Linux, macOS and Windows. Release archives bundle a Java 25 runtime built with `jlink` (Eclipse Temurin; Azul Zulu on Windows arm64). Archives are not code-signed.
<!-- platform-support:end -->

## Build from source

You need a JDK, version 17 or newer. Nothing else is downloaded.

```sh
java build/Build.java              # clean, compile, jar, test
java build/Build.java all dist     # ... and the release archive for this OS/CPU
java build/Build.java test --tests Tail
java build/Build.java help
```

| Command | Produces |
|---|---|
| `compile` | `out/classes` (and `out/classes-22` on JDK 22+) |
| `jar` | `out/applogger.jar`, runs with `java -jar` on Java 17+ |
| `test` | runs the test suite against the JAR |
| `dist` | `out/dist/applogger-<version>-<os>-<arch>/`, its `.tar.gz` (`.zip` on Windows) and `.sha256` |

The JAR is a **multi-release JAR**: Java 17 sees the base classes, Java 22+ additionally loads the FFM-based Windows service host from `META-INF/versions/22`. `dist` uses `jlink` to build a runtime with only the three modules App Logger needs (`java.base`, `jdk.httpserver`, `jdk.charsets`), so each archive is built on its own OS and CPU.

The build writes the `.tar.gz` itself, without the system `tar`: every entry is owned by root (`0:0`), so `sudo tar xzf … -C /opt` produces the root-owned tree a system service requires, and with `SOURCE_DATE_EPOCH` set two builds of the same commit are byte-identical. Releases are published only from version tags whose commit is on `main`.

A `Dockerfile` is included for building your own container image (it runs as a non-root user). Details in [docs/BUILDING.md](docs/BUILDING.md).

## Project layout and architecture

```text
build/Build.java          JDK-only build script
src/main/java             application, Java 17
src/main/java22           Java 22+ overlay (native Windows service host)
src/main/resources        dashboard (HTML, CSS, JS, SVG)
src/test/java             tests and the in-repo test kit
src/dist                  launchers and example config for release archives
skills/app-logger         agent skill (SKILL.md + references), bundled into the JAR
install.sh, install.ps1   one-line installers for macOS/Linux and Windows
npm/                      npx launcher (@app-logger/app-logger), plain Node.js, no dependencies
.claude-plugin/           Claude Code plugin and marketplace manifests
ci/                       smoke, installer and service end-to-end scripts
brand/                    logo, screenshots, brand guide
docs/                     specification, research and guides
```

| Package (`com.yarlis.applogger.…`) | Responsibility |
|---|---|
| `App` | Lifecycle: load config, start scanner and HTTP server, shut down. |
| `cli` | Entry point, commands, setup wizard, help. |
| `config` | Config model, parser, value types, lookup. |
| `tail` | Glob matcher, path resolution, backwards tail reader. |
| `scan` | Scheduler and immutable snapshots. |
| `http` | HTTP server, router, auth, JSON views. |
| `service` | Service definitions (pure renderers) and OS service managers. |
| `service.windows` | Native Windows service host (FFM on Java 22+, stub on 17–21). |
| `util` | Logging, JSON writer, platform detection. |

How the pieces fit, threading, the tail algorithm and the build pipeline: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). The behaviour contract: [docs/SPEC.md](docs/SPEC.md).

## Troubleshooting and FAQ

**"the port is already in use"**
```text
applogger: cannot listen on 127.0.0.1:8765: the port is already in use (choose another port or stop the other program)
```
Another program (often another App Logger) has the port. Set another `port` in `[server]` (or `--port` in ad-hoc mode), or stop the other process. A different message, `Cannot assign requested address (check that [server] host is an address of this machine…)`, means `host` is not an address of this machine.

**"Refusing to install a system service: these files are not safe to run as root"**
The listed files or directories are not owned by root or are writable by others, typically because the archive was unpacked as a normal user or the config lives in your home directory. Unpack as root under `/opt` (`sudo tar xzf … -C /opt`) and put the config in `/etc/applogger`, or fix ownership as the message shows. Details in [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md#background-services).

**A source shows `error: … is a symbolic link; set follow-symlinks = true …`**
The log path is a symbolic link, which App Logger does not follow by default. Point `path` at the real file, or set `follow-symlinks = true` for that source if you control the link.

**A source shows `error: permission denied`**
The account running App Logger cannot read the file. `applogger check` shows `unreadable` for it. Grant read access (for example add the account to the log's group, such as `adm` on Debian/Ubuntu), or run the service with a scope that can read it.

**A source stays `missing`**
Nothing matches the path yet. Run `applogger check` to see the resolved path. Remember: relative paths are relative to the config file's directory; globs are case-sensitive except on Windows; `${VAR:-default}` inside a service uses the service's environment, not your shell's.

**401 or 403 from the API**
401: send the token in a header (`Authorization: Bearer <token>`), not in the URL. 403 "Host header must be localhost…" or "anonymous access is only for direct local clients; set [server] token to use App Logger behind a proxy": the server has no token and the request came through a proxy or with another host name. Set a `token` in `[server]` and send it from the client or the proxy.

**The service does not start**
Run `applogger service status [--scope system]`, then read the service's log: Linux `journalctl -u applogger.service -n 50` (system) or `journalctl --user-unit applogger.service -n 50` (user); macOS `~/Library/Logs/AppLogger/applogger.log` or `/Library/Logs/AppLogger/applogger.log`; Windows `%LOCALAPPDATA%\AppLogger\logs\applogger.log` or `%ProgramData%\AppLogger\logs\applogger.log`, plus Event Viewer > Windows Logs > System. Most failures are a config error (`applogger check --config <file>`), a moved install folder, or a `--run-as` account that cannot read the config or the logs.

<a id="macos-says-cannot-be-opened"></a>**macOS says the app "cannot be opened" or "is damaged"**
The archives are not signed or notarised, and files downloaded with a browser carry the quarantine attribute. After checking the checksum, remove it from the unpacked folder:
```sh
xattr -dr com.apple.quarantine applogger-0.1.1-macos-arm64
```
Downloads made with `curl` are normally not quarantined.

**Windows SmartScreen warns about the app**
The archives are not code-signed. Before unpacking, right-click the `.zip` > Properties > tick **Unblock**, or run `Unblock-File applogger-0.1.1-windows-x64.zip`. If a "Windows protected your PC" dialog still appears, choose **More info** > **Run anyway** only if the checksum matched `SHA256SUMS`.

**Lines look like `l i n e   o n e` or contain odd characters**
The file is not UTF-8. PowerShell 5.1 redirection (`>`) and many Windows tools write UTF-16LE. Set `charset = UTF-16LE` (or `UTF-16` when the file starts with a byte-order mark), or `windows-1252` for legacy Windows text.

**A source shows `scan timed out after 30 s` or `include/exclude took too long on a line`**
The first means reading the file blocked (for example a network file system that stopped answering); the source recovers on its own once the read returns. The second means an `include`/`exclude` pattern backtracks too much: anchor it and avoid several `.*` ([safe patterns](docs/CONFIGURATION.md#writing-safe-patterns)).

**Lines end with `…`**
They were longer than `max-line-length` (default 8192 characters). Raise it, up to 1048576.

**Fewer lines than `lines`, and `truncated: true`**
The last `lines` lines did not fit in `max-scan-bytes` (default 16 MB) from the end of the file, usually because `include` matches rarely. Raise `max-scan-bytes` or lower `lines`.

**Does App Logger lock my log file?**
No. It opens files read-only for the duration of one scan. On Windows the file is opened with read, write and delete sharing, so the application can keep writing, rename and delete it.

More symptoms, causes and fixes, including how to turn on debug logging: [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md).

## Roadmap

Not implemented yet. Ideas under consideration, in no particular order:

- Live streaming of new lines (Server-Sent Events).
- Built-in TLS.
- Prometheus-style metrics endpoint.
- Charset auto-detection.
- Packages for Homebrew, Scoop and winget.
- Signed and notarised binaries.

Suggestions are welcome in [issues](https://github.com/YarlisAISolutions/app-logger/issues).

## Contributing

Contributions are welcome. You need a JDK and nothing else. Read [CONTRIBUTING.md](CONTRIBUTING.md) for the build, the test kit, the zero-dependency and Java 17 rules, and the pull request flow. Please follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Licence

App Logger is licensed under the [Apache License, Version 2.0](LICENSE). It has no third-party runtime, build or test dependencies.

Release archives bundle an OpenJDK runtime image built with `jlink` from Eclipse Temurin (Azul Zulu for Windows on Arm). OpenJDK is licensed under the GNU General Public License, version 2, with the Classpath Exception; its licence files are included in each archive under `runtime/legal/`. See [NOTICE](NOTICE). Changes are listed in [CHANGELOG.md](CHANGELOG.md).

## About the author

App Logger is created and maintained by **Sireesh "Siri" Yarlagadda**, a Principal Java & Cloud Architect with 18+ years of experience. His core expertise covers Java/Spring Boot, AWS, Kafka, AI/LLM/MCP platforms, and fintech/payments infrastructure, with prior tenures at Fidelity Investments, Bank of America, American Express and HCL America. He is an AWS Certified Solutions Architect and Oracle Java certified, and is based in Apex, North Carolina. He is the founder of Yarlis, an AI platform ecosystem. His engineering philosophy combines systems-first thinking, hexagonal/DDD architecture, open-source vendor-agnostic tooling, and multi-agent orchestration.

He built App Logger to apply that philosophy to an everyday problem: reading the end of a log on a machine where you have no shell. The result is a dependency-free, vendor-agnostic tool that works the same way for any app on any OS.

App Logger is a Yarlis open-source project.

- GitHub: [github.com/siri1410](https://github.com/siri1410)
- Yarlis on GitHub: [github.com/YarlisAISolutions](https://github.com/YarlisAISolutions)
