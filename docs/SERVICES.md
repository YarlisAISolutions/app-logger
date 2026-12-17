# Running App Logger as a background service

`applogger service` registers App Logger with the operating system's own service
manager, so it starts at boot or login, restarts after a crash and keeps running
without a terminal. No extra software is installed: App Logger writes a systemd unit,
a launchd property list, a Windows service or a Task Scheduler task, and runs the
system's own tools.

## Contents

- [Overview](#overview)
- [Before you install](#before-you-install)
- [Commands and options](#commands-and-options)
- [Linux (systemd)](#linux-systemd)
- [macOS (launchd)](#macos-launchd)
- [Windows](#windows)
- [Other operating systems](#other-operating-systems)
- [Where the logs go](#where-the-logs-go)
- [Running several instances](#running-several-instances)
- [Upgrading](#upgrading)
- [Uninstalling](#uninstalling)
- [Troubleshooting](#troubleshooting)
- [How the native Windows service works](#how-the-native-windows-service-works)

## Overview

| OS | Scope | Mechanism | Definition | Runs as | Starts | Own log |
|---|---|---|---|---|---|---|
| Linux | user | systemd user unit | `${XDG_CONFIG_HOME:-~/.config}/systemd/user/<name>.service` | you | at login (at boot with lingering) | journal |
| Linux | system | systemd system unit | `/etc/systemd/system/<name>.service` | root, or `--run-as` account | at boot | journal |
| macOS | user | launchd agent | `~/Library/LaunchAgents/<label>.plist` | you | at login | `~/Library/Logs/AppLogger/<name>.log` |
| macOS | system | launchd daemon | `/Library/LaunchDaemons/<label>.plist` | root, or `--run-as` account | at boot | `/Library/Logs/AppLogger/<name>.log` |
| Windows | user | Task Scheduler, logon trigger | task `\AppLogger\<name>` | you (least privilege) | at logon | `%LOCALAPPDATA%\AppLogger\logs\<name>.log` |
| Windows | system | native Windows service (Java 22+) | service `AppLogger` or `AppLogger-<name>` | LocalSystem | at boot (automatic) | `%ProgramData%\AppLogger\logs\<name>.log` |
| Windows | system | Task Scheduler, boot trigger (fallback, or `--mode task`) | task `\AppLogger\<name>` | SYSTEM | at boot | `%ProgramData%\AppLogger\logs\<name>.log` |
| Other | — | not supported | `service print` shows a `nohup` command | | | |

- `<name>` is `applogger` unless you pass `--name`.
- `<label>` is `com.yarlis.applogger`, or `com.yarlis.applogger.<name>` for another name.
- The Windows service name is `AppLogger` (display name "App Logger"), or
  `AppLogger-<name>` (display name "App Logger (<name>)").

Every definition runs the same command:

```text
<java> -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 [-Xrs] -jar <applogger.jar> run --config <absolute config path> [--log-file <log>]
```

`-Xrs` is added for Windows system scope (native service and task), so the JVM keeps
running when an interactive user logs off. For system scope on Linux and macOS, the
definition uses the real paths, with symbolic links resolved.

`<java>` is the Java that ran the `install` command: the bundled `runtime/bin/java`
when you use a release archive, otherwise the Java you started the JAR with. The
service therefore keeps using files in the folder you installed from. Do not delete
or move that folder while a service uses it.

Restart on failure:

| Mechanism | Policy |
|---|---|
| systemd | `Restart=on-failure`, `RestartSec=5`. `SuccessExitStatus=143` so a normal stop (the JVM exits with 143 on SIGTERM) is not counted as a failure. |
| launchd | `KeepAlive=true`, `ThrottleInterval=10` (at most one restart every 10 s). |
| Windows service | Recovery actions: restart after 5 s, 5 s, then 60 s; the failure count resets after one day. `sc.exe failureflag 1` applies them after a failed start too (for example when the port is still busy at boot), not only after a crash. |
| Task Scheduler | `RestartOnFailure` every minute, up to 999 times. `ExecutionTimeLimit=PT0S` removes the default 72-hour limit. |

## Before you install

1. **Unpack to a stable location.** The service keeps running files from there. For a
   system service the location must be one that only administrators can change:

   | OS | Install | Config |
   |---|---|---|
   | Linux | `sudo tar xzf applogger-0.1.1-linux-x64.tar.gz -C /opt`, then `sudo mv /opt/applogger-0.1.1-linux-x64 /opt/applogger` | `/etc/applogger/applogger.conf` |
   | macOS | the same, under `/opt` (or `/usr/local`) | `/Library/Application Support/AppLogger/applogger.conf` |
   | Windows | `C:\Program Files\App Logger` (unpack from an elevated prompt) | `C:\Program Files\App Logger\conf\applogger.conf`, or `C:\ProgramData\AppLogger\applogger.conf` restricted with `icacls` |

   The release `.tar.gz` stores every entry as owned by root (`0:0`), so unpacking it
   with `sudo` gives a root-owned tree. Never use a folder created directly under `C:\`
   or in a user profile for a Windows system service: other accounts can write there by
   default. For a user service any folder you own is fine.
2. **Create and check a configuration file.** `install` needs one and stores its
   absolute path:
   ```sh
   applogger check --config /etc/applogger/applogger.conf
   ```
   A system service only takes its config from `--config`, `APPLOGGER_CONFIG`, the
   system config directory or `<install>/conf`, never from `./applogger.conf` or your
   user config directory. If you wrote the file with `applogger setup` as a normal
   user, copy it as root: `sudo install -m 600 -o root ~/.config/applogger/applogger.conf /etc/applogger/applogger.conf`.
3. **Linux and macOS system scope: everything must be root-owned.** `install` checks
   the Java runtime, the JAR, the config file and every directory above them. Each must
   be owned by root, must not be a symbolic link, and must not be writable by others or
   by a group other than root's (or `admin` on macOS). Otherwise it refuses:

   ```text
   error: Refusing to install a system service: these files are not safe to run as root:
     /opt/applogger-bad/runtime/bin/java - is not owned by root (owner uid 1000, gid 1000, mode 0755 (rwxr-xr-x))
     /opt/applogger-bad - is not owned by root, is writable by group 1000 (owner uid 1000, gid 1000, mode 0775 (rwxrwxr-x))
     /opt/applogger-bad/lib/applogger.jar - is not owned by root (owner uid 1000, gid 1000, mode 0644 (rw-r--r--))
     ...
   The service runs as root: whoever can change these files can run code or read any file as root.
   Fix it in one of these ways:
     - install App Logger in a root-owned location such as /opt or /usr/local and keep the config in /etc/applogger; extract release archives as root (sudo tar -xzf applogger-*.tar.gz -C /opt);
     - or make the listed paths root-owned and not writable by others: sudo chown -R root:root <dir>; sudo chmod -R go-w <dir>.
   To install anyway (not recommended), add --force.
   ```

   `--force` installs anyway and prints the same list as a `WARNING`. `service print`
   and `install --dry-run` only warn. Check by hand with
   `ls -ld / /opt /opt/applogger /opt/applogger/lib /etc /etc/applogger /etc/applogger/applogger.conf`.
4. **Windows system scope: location warnings.** App Logger does not read ACLs. It warns
   when the runtime, the JAR or the config is outside `C:\Program Files` and the
   Windows folder, and when the config is under `C:\ProgramData` (readable by Users):

   ```text
   WARNING: C:\ProgramData\AppLogger is outside Program Files and the Windows folder. The service runs as LocalSystem, so only Administrators must be able to modify that folder. 'C:\Program Files\...' is safe; folders created directly under C:\ and user profiles are writable by other accounts by default. Check with: icacls "C:\ProgramData\AppLogger"
   WARNING: the config C:\ProgramData\AppLogger\applogger.conf is under C:\ProgramData, which Users can read by default; a token in it is readable by every local user. Restrict it with: icacls "C:\ProgramData\AppLogger\applogger.conf" /inheritance:r /grant:r Administrators:F SYSTEM:F
   ```

   The warnings depend only on the location: they appear even after you have
   restricted the file, and do not appear for `C:\Program Files`, which Users can read
   too. Restrict a config that holds a token wherever it is.
5. **Choose the account.** A user service runs as you. A system service runs as root
   (Linux, macOS) or LocalSystem/SYSTEM (Windows) and can read every file. On Linux and
   macOS prefer `--run-as USER[:GROUP]` with a dedicated account that can read only the
   logs (and the config):
   ```sh
   sudo useradd --system --no-create-home --shell /usr/sbin/nologin applogger
   sudo chown root:applogger /etc/applogger/applogger.conf && sudo chmod 640 /etc/applogger/applogger.conf
   sudo applogger service install --scope system --run-as applogger --config /etc/applogger/applogger.conf
   ```
   The config stays root-owned (required) and becomes readable by the account's group.
6. **Know your privileges.** `--scope system` needs `sudo` on Linux and macOS and an
   elevated terminal ("Run as administrator") on Windows. If you lack them, App Logger
   stops before changing anything and prints the exact command to run.
7. **Variables.** `${NAME}` in the config is resolved in the service's environment,
   which is not your shell's. A fallback (`${CATALINA_BASE:-/opt/tomcat}`) is the
   reliable way to use variables in a service config.

## Commands and options

```text
applogger service install   [--scope user|system] [--name NAME] [--config FILE]
                            [--start always|on-demand|scheduled] [--window HH:MM-HH:MM] [--days LIST]
                            [--mode auto|native|task] [--run-as USER[:GROUP]] [--force] [--dry-run]
applogger service uninstall [--scope user|system] [--name NAME]
applogger service start|stop|restart|status [--scope user|system] [--name NAME]
applogger service print     [--scope user|system] [--name NAME] [--config FILE]
                            [--start …] [--window …] [--days …] [--mode auto|native|task] [--run-as USER[:GROUP]]
applogger service help      (also: applogger help service)
applogger start|stop|restart [--scope user|system] [--name NAME]    # short for service start|stop|restart
```

| Command | Does |
|---|---|
| `install` | Writes the definition, enables start at boot/login, starts the service now. Re-running it replaces the definition and restarts the service. `--start on-demand` and `--start scheduled` change this: see [When the service runs](#when-the-service-runs). |
| `uninstall` | Stops the service and removes its definition. Your config and logs stay. Prints "is not installed; nothing to do" if there is nothing to remove. |
| `start` | Starts the installed service. |
| `stop` | Stops it. An always-on service starts again at the next boot or login, a scheduled one also at its next window start (not on macOS: there it needs `start`, a boot or a login), an on-demand one only when you start it. |
| `restart` | Stops and starts it. |
| `status` | Prints state, definition location, log location and health URL. |
| `print` | Prints the definition `install` would write. Changes nothing. |

| Option | Default | Meaning |
|---|---|---|
| `--scope user\|system` | `user` | Per-user service or machine-wide service. |
| `--name NAME` | `applogger` | Instance name: 1–32 characters from `A-Z a-z 0-9 . _ -`, starting with a letter or digit. Use the same `--name` and `--scope` for every later command. |
| `--config FILE` | lookup order | Config file for `install` and `print`. A leading `~` is expanded. Without it: `APPLOGGER_CONFIG` (a missing file is an error), then for user scope `./applogger.conf` and the user config directory, then the system config directory and `<install>/conf`. System scope skips the two user locations. |
| `--start always\|on-demand\|scheduled` | `always` | `install` and `print` only: when the service runs. See [When the service runs](#when-the-service-runs). |
| `--window HH:MM-HH:MM` | | Run window of a scheduled service, local time, 24-hour clock. Given alone it implies `--start scheduled`. |
| `--days LIST` | `daily` | Days the window starts on: `mon-fri`, `mon,wed,sat`, `fri-mon` or `daily`. |
| `--mode auto\|native\|task` | `auto` | Windows only; see [Windows](#windows). Ignored with a note elsewhere. |
| `--run-as USER[:GROUP]` | root | Linux and macOS, `--scope system`, `install` and `print` only: run the service as this account (systemd `User=`/`Group=`, launchd `UserName`/`GroupName`). Names: letters, digits, `_ . -`, starting with a letter or `_`, at most 32 characters. |
| `--force` | | With `install` only: install a system service even though its files are not root-owned. Not recommended. |
| `--dry-run` | | With `install` only: print the definition, the account (`Runs as:`) and every file and command, change nothing. |

`status` exit codes, usable in scripts:

| Code | Meaning |
|---|---|
| 0 | running |
| 1 | state unknown, or the command failed |
| 2 | usage error |
| 3 | installed but stopped |
| 4 | not installed |

```text
$ applogger service status --scope system
App Logger service 'applogger' (system scope, systemd system unit)
  State:      not installed (no unit file at /etc/systemd/system/applogger.service)
  Definition: /etc/systemd/system/applogger.service
  Install:    sudo applogger service install --scope system --config FILE
$ echo $?
4
```

`install` refuses to run when App Logger was started from a classes directory instead
of a JAR, because a service needs a stable JAR. Use a release archive or
`java -jar applogger.jar`.

## When the service runs

| `--start` | When it runs | After a crash |
|---|---|---|
| `always` (default) | From boot (`--scope system`) or login (`--scope user`). `install` starts it now. | Restarted. |
| `on-demand` | Only after `applogger service start`, until `applogger service stop` or the next restart of the machine. `install` does not start it, and nothing starts it at boot or login. | Restarted while it is started. |
| `scheduled` | Inside `--window HH:MM-HH:MM` on `--days`. It is started at the window start and at boot or login, and exits by itself when the window ends. `install` starts it now only if the window is open. | Restarted inside the window. |

`install` prints a `Starts:` line with the choice. To change the mode, run `install`
again with the new options: it replaces the definition.

```text
$ applogger service install --start on-demand --config ~/.config/applogger/applogger.conf
Installed App Logger service 'applogger' as a launchd agent. It is not running.
  Starts:     on demand: only when you start it, until it is stopped or the machine restarts (not at login)
  Start:      applogger service start
```

### Schedule syntax

- `--window HH:MM-HH:MM`: start and end as local wall-clock time on the 24-hour
  clock (`00:00` to `23:59`). The start is inside the window, the end is not.
- An end before the start crosses midnight and belongs to the day it starts on:
  `--window 22:00-06:00 --days fri` runs from Friday 22:00 to Saturday 06:00.
- `--days`: three-letter or full English day names, separated by commas, with ranges
  (`mon-fri`; `fri-mon` wraps over the weekend), or `daily`. Default `daily`.
- Start and end must differ. The closest to all day on some days only is `00:00-23:59`: the end is not part of the window, so the service is down for the last minute of each day.
- `service stop` on a scheduled service: on Linux and Windows it starts again at the next window start. On macOS a stopped scheduled service stays stopped until `service start` or the next boot or login: stopping unloads the launchd job, and its calendar trigger with it.
- Times follow the machine's time zone, including daylight-saving changes.

### How a schedule is carried out

A scheduled service runs `applogger run --config … --window … --days …`. The window is
enforced by App Logger itself:

- Started outside the window, it logs `outside the run window …: not starting. Next
  start: …` and exits with code 0.
- Inside the window it checks the clock at least every 20 seconds. When the window
  has ended it logs `the run window … has ended: stopping`, closes the HTTP server
  and exits with code 0. A suspended laptop or a changed clock is noticed the same way.
- Exit code 0 is a normal end for every service manager, so nothing restarts it.

The operating system only has to start it:

| OS | Started by | Definition |
|---|---|---|
| Linux | `<name>.timer` (`OnCalendar=…`, `Persistent=true`) next to the unit, plus the enabled unit at boot or login | `service print` shows both files |
| macOS | `StartCalendarInterval` (one entry per day) and `RunAtLoad`; `KeepAlive` only after a failed exit | one plist |
| Windows | a weekly `CalendarTrigger` next to the boot or logon trigger | a Task Scheduler task, also for `--scope system` |

A start missed because the machine was off or asleep is made up for at the next boot,
login or wake-up; if the window is over by then, App Logger exits at once.

### On demand on each OS

| OS | What `install --start on-demand` registers |
|---|---|
| Linux | The unit file, not enabled and not started. `service start` is `systemctl start`. |
| macOS | The plist with `RunAtLoad` false, loaded but not started. It is restarted only after a crash (`KeepAlive` → `Crashed`). |
| Windows, native service | Startup type Manual, not started. Crash recovery stays on. |
| Windows, task | A task without triggers. `service start` is `schtasks /Run`. |

### Windows: one mechanism at a time

A system-scope install checks whether the other mechanism (native service or Task
Scheduler task) already holds a service of the same name and removes it first, so a
service is never registered twice. This is what happens when an always-on native
service is re-installed as scheduled.

## Linux (systemd)

### Prerequisites

- systemd as the init system: `/run/systemd/system` exists and `systemctl` is on the
  `PATH`. Otherwise see [Other operating systems](#other-operating-systems).
- User scope: a working user service manager. Log in directly (not via `su` or
  `sudo -u`). To keep the service running after logout and start it at boot, enable
  lingering once: `sudo loginctl enable-linger <you>`.

### System scope

```sh
sudo applogger service install --scope system --config /etc/applogger/applogger.conf
applogger service status --scope system
journalctl -u applogger.service -f
```

The generated unit (real output of `service print --scope system`):

```ini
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

What `install` runs:

```text
  would write /etc/systemd/system/applogger.service (656 bytes)
  would run: systemctl daemon-reload
  would run: systemctl enable --now applogger.service
```

(When the unit already existed, `install` also runs `systemctl restart` so the new
definition takes effect.)

Notes:

- Without `--run-as` the unit has no `User=` line, so the service runs as **root**.
  `NoNewPrivileges=true` and `ProtectSystem=full` (read-only `/usr`, `/boot`, `/etc`)
  limit what it can do. If `[log] file` points under `/etc` or `/usr`, writing it
  fails; use `/var/log/applogger/` (writable by the service account).
- With `--run-as applogger:adm` (real output of `service print --scope system --run-as applogger:adm`),
  the `[Service]` section gains two lines:
  ```ini
  WorkingDirectory=/etc/applogger
  User=applogger
  Group=adm
  Restart=on-failure
  ```
  On Debian and Ubuntu, group `adm` can read most of `/var/log`. `install` then prints
  `Runs as:    applogger:adm` and a note that the account must be able to read the
  config file and every log file the config names.
- `WorkingDirectory` is the config file's directory.
- Paths with spaces, `%` or `$` are quoted and escaped for systemd.

### User scope

```sh
applogger service install --config ~/.config/applogger/applogger.conf
applogger service status
journalctl --user-unit applogger.service -f
```

The unit is written to `~/.config/systemd/user/applogger.service` (or
`$XDG_CONFIG_HOME/systemd/user/`). It is the same as the system unit except:

```ini
ExecStart=/opt/applogger/runtime/bin/java -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 -jar /opt/applogger/lib/applogger.jar run --config /home/you/.config/applogger/applogger.conf
WorkingDirectory=/home/you/.config/applogger
...
[Install]
WantedBy=default.target
```

and it has no `ProtectSystem=` line, because file-system sandboxing is often not
available to user units and would make the unit fail with `226/NAMESPACE`.

After installing, App Logger prints a reminder:

```text
Note: A user service runs only while you are logged in. To keep it running after logout and start it at boot, run once: sudo loginctl enable-linger you
```

### Successful install output

From the code (this sandbox has no systemd). The `Runs as:` line shows `root`,
`<user>[:<group>]` or, for user scope, your name:

```text
Installed App Logger service 'applogger' as a systemd user unit and started it.
  Definition: /home/you/.config/systemd/user/applogger.service
  Config:     /home/you/.config/applogger/applogger.conf
  Runs as:    you (you)
  Logs:       journalctl --user-unit applogger.service -f
  Health:     http://127.0.0.1:8765/api/v1/health
  Status:     applogger service status
  Uninstall:  applogger service uninstall
```

## macOS (launchd)

### User scope (LaunchAgent)

```sh
applogger service install --config ~/Library/Application\ Support/AppLogger/applogger.conf
applogger service status
tail -f ~/Library/Logs/AppLogger/applogger.log
```

The plist written to `~/Library/LaunchAgents/com.yarlis.applogger.plist`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>com.yarlis.applogger</string>
  <key>ProgramArguments</key>
  <array>
    <string>/Users/you/applogger-0.1.1-macos-arm64/runtime/bin/java</string>
    <string>-XX:+UseSerialGC</string>
    <string>-Xms16m</string>
    <string>-Xmx256m</string>
    <string>-Dfile.encoding=UTF-8</string>
    <string>-jar</string>
    <string>/Users/you/applogger-0.1.1-macos-arm64/lib/applogger.jar</string>
    <string>run</string>
    <string>--config</string>
    <string>/Users/you/Library/Application Support/AppLogger/applogger.conf</string>
  </array>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>ProcessType</key>
  <string>Background</string>
  <key>ThrottleInterval</key>
  <integer>10</integer>
  <key>WorkingDirectory</key>
  <string>/Users/you/Library/Application Support/AppLogger</string>
  <key>StandardOutPath</key>
  <string>/Users/you/Library/Logs/AppLogger/applogger.log</string>
  <key>StandardErrorPath</key>
  <string>/Users/you/Library/Logs/AppLogger/applogger.log</string>
</dict>
</plist>
```

(Rendered by App Logger's own `LaunchdPlist` renderer for these example paths.)
`ProgramArguments` is an argument array, so paths with spaces need no quoting.
App Logger's log goes to stderr, which launchd sends to the log file; `--log-file` is
therefore not passed.

`install` runs `launchctl bootout` (to replace a running copy), then
`launchctl bootstrap gui/<uid> <plist>`, falling back to the `user/<uid>` domain when
there is no GUI session (for example over SSH), then `launchctl kickstart -k`.

### System scope (LaunchDaemon)

```sh
sudo applogger service install --scope system --config "/Library/Application Support/AppLogger/applogger.conf"
sudo applogger service status --scope system
tail -f /Library/Logs/AppLogger/applogger.log
```

The plist goes to `/Library/LaunchDaemons/com.yarlis.applogger.plist`, is loaded into
the `system` domain and runs as root. The installation (for example `/opt/applogger`)
and the config must be root-owned, as on Linux; on macOS group `admin` may also have
write access, because its members can become root anyway.

With `--run-as _applogger:admin` the plist gains (rendered by `LaunchdPlist`):

```xml
  <key>UserName</key>
  <string>_applogger</string>
  <key>GroupName</key>
  <string>admin</string>
```

The account must exist and must be able to read the config and the logs.

### Stop and start on macOS

`KeepAlive` would restart a killed process, so `service stop` **unloads** the job
(`launchctl bootout`). The plist stays and is loaded again at the next login or boot,
or by `service start`. While unloaded, `status` reports `stopped (not loaded)` and
exits 3.

## Windows

### Choosing a mechanism

| `--mode` | User scope | System scope |
|---|---|---|
| `auto` (default) | Task Scheduler at logon | Native Windows service on Java 22+, else Task Scheduler at boot |
| `native` | error: needs `--scope system` | Native Windows service; error on Java 17–21 |
| `task` | Task Scheduler at logon | Task Scheduler at boot, as SYSTEM |

Release archives bundle Java 25, so `auto` gives a native service for system scope.
With the plain JAR on Java 17–21, system scope falls back to Task Scheduler.

For `status`, `start`, `stop`, `restart` and `uninstall` in `auto` mode, App Logger
finds whichever kind is installed (service first, then task).

### System scope: native Windows service

In an elevated PowerShell:

```powershell
$al = 'C:\Program Files\App Logger\bin\applogger.bat'
$conf = 'C:\Program Files\App Logger\conf\applogger.conf'
& $al service install --scope system --config $conf
& $al service status --scope system
Get-Content -Wait -Tail 50 C:\ProgramData\AppLogger\logs\applogger.log
```

The service is created by a PowerShell script passed to
`powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand …`
(Base64 of UTF-16LE text, so no argument quoting is involved). See it with
`service print --scope system`:

```powershell
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$name = 'AppLogger'
if (Get-Service -Name $name -ErrorAction SilentlyContinue) {
    Stop-Service -Name $name -Force -ErrorAction SilentlyContinue
    $deleted = & "$env:SystemRoot\System32\sc.exe" delete $name
    if ($LASTEXITCODE -ne 0) { throw "sc.exe delete exited with code ${LASTEXITCODE}: $deleted" }
    $deadline = (Get-Date).AddSeconds(30)
    while ((Get-Service -Name $name -ErrorAction SilentlyContinue) -and ((Get-Date) -lt $deadline)) {
        Start-Sleep -Milliseconds 250
    }
    if (Get-Service -Name $name -ErrorAction SilentlyContinue) {
        throw "Service $name is marked for deletion but still exists. Close services.msc, Event Viewer and other tools that have it open, then try again."
    }
}
New-Service -Name $name -BinaryPathName '"C:\Program Files\App Logger\runtime\bin\java.exe" --enable-native-access=ALL-UNNAMED -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 -Xrs -jar "C:\Program Files\App Logger\lib\applogger.jar" service run-native --name AppLogger --config "C:\ProgramData\AppLogger\applogger.conf" --log-file "C:\ProgramData\AppLogger\logs\applogger.log"' -DisplayName 'App Logger' -Description 'App Logger - tails application logs and serves them over HTTP' -StartupType Automatic | Out-Null
$failure = & "$env:SystemRoot\System32\sc.exe" failure $name reset= 86400 actions= restart/5000/restart/5000/restart/60000
if ($LASTEXITCODE -ne 0) { throw "sc.exe failure exited with code ${LASTEXITCODE}: $failure" }
$flag = & "$env:SystemRoot\System32\sc.exe" failureflag $name 1
if ($LASTEXITCODE -ne 0) { throw "sc.exe failureflag exited with code ${LASTEXITCODE}: $flag" }
Start-Service -Name $name
Write-Output "Service $name installed and started."
```

(Rendered by `WindowsServiceScript` for an install in `C:\Program Files\App Logger`
with the config in `C:\ProgramData\AppLogger`.) `sc.exe` is called by its absolute
path under `%SystemRoot%\System32`, as are `schtasks.exe`, `whoami.exe` and Windows
PowerShell, so a program with the same name in the current folder is never run.

The service:

- appears in `services.msc` as **App Logger**, startup type Automatic;
- runs as LocalSystem, with `-Xrs` so an interactive user logging off does not stop it;
- is restarted by the Service Control Manager after a crash and after a failed start;
- is controlled with `service start|stop|restart` or the usual `Start-Service`,
  `Stop-Service`, `sc.exe`;
- writes its own log to `%ProgramData%\AppLogger\logs\<name>.log`; start-up failures
  also appear in Event Viewer > Windows Logs > System.

### System scope: Task Scheduler

```powershell
& $al service install --scope system --mode task --config $conf
```

The task `\AppLogger\applogger` is registered with `schtasks /Create /XML` from this
definition (UTF-16 with a byte-order mark), then started with `schtasks /Run`:

```xml
<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo>
    <Description>App Logger - tails application logs and serves them over HTTP</Description>
    <URI>\AppLogger\applogger</URI>
  </RegistrationInfo>
  <Triggers>
    <BootTrigger>
      <Enabled>true</Enabled>
    </BootTrigger>
  </Triggers>
  <Principals>
    <Principal id="Author">
      <UserId>S-1-5-18</UserId>
      <RunLevel>HighestAvailable</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <AllowHardTerminate>true</AllowHardTerminate>
    <StartWhenAvailable>true</StartWhenAvailable>
    <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>
    <IdleSettings>
      <StopOnIdleEnd>false</StopOnIdleEnd>
      <RestartOnIdle>false</RestartOnIdle>
    </IdleSettings>
    <AllowStartOnDemand>true</AllowStartOnDemand>
    <Enabled>true</Enabled>
    <Hidden>false</Hidden>
    <RunOnlyIfIdle>false</RunOnlyIfIdle>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <Priority>7</Priority>
    <RestartOnFailure>
      <Interval>PT1M</Interval>
      <Count>999</Count>
    </RestartOnFailure>
  </Settings>
  <Actions Context="Author">
    <Exec>
      <Command>C:\Program Files\App Logger\runtime\bin\java.exe</Command>
      <Arguments>-XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 -Xrs -jar &quot;C:\Program Files\App Logger\lib\applogger.jar&quot; run --config &quot;C:\ProgramData\AppLogger\applogger.conf&quot; --log-file &quot;C:\ProgramData\AppLogger\logs\applogger.log&quot;</Arguments>
      <WorkingDirectory>C:\ProgramData\AppLogger</WorkingDirectory>
    </Exec>
  </Actions>
</Task>
```

`S-1-5-18` is the SYSTEM account. The XML is written to a temporary file with a random
name, which is deleted after registration. XML is used, rather than `schtasks /Create` options,
because only XML can turn off the 72-hour execution limit and set restart on failure.

### User scope: Task Scheduler at logon

No elevation needed:

```powershell
& $al service install --config $env:APPDATA\AppLogger\applogger.conf
& $al service status
```

The user task differs from the system task in these elements:

```xml
  <Triggers>
    <LogonTrigger>
      <Enabled>true</Enabled>
      <UserId>CORP\you</UserId>
    </LogonTrigger>
  </Triggers>
  <Principals>
    <Principal id="Author">
      <UserId>CORP\you</UserId>
      <LogonType>InteractiveToken</LogonType>
      <RunLevel>LeastPrivilege</RunLevel>
    </Principal>
  </Principals>
  ...
      <Command>C:\Program Files\App Logger\runtime\bin\javaw.exe</Command>
```

`javaw.exe` runs without a console window. The log goes to
`%LOCALAPPDATA%\AppLogger\logs\applogger.log`. The task runs only while you are logged on.

### Elevation

`--scope system` from a normal terminal stops before changing anything:

```text
error: A system service needs administrator rights, and this terminal is not elevated. Open an elevated terminal (right-click PowerShell or Terminal > Run as administrator) and run:
  <the same command>
Or install it for your user only with --scope user.
```

(Message from the code; the second line shows your exact command.)

## Other operating systems

On Linux without systemd (for example Alpine with OpenRC, or a container), `install`,
`start`, `stop`, `restart`, `status` and `uninstall` stop with:

```text
error: systemd is not running on this machine (no /run/systemd/system, or systemctl is not on the PATH), so App Logger cannot install itself as a service here.
Show the unit file to adapt it for your init system: applogger service print
Or run it in the background yourself:
  nohup applogger run --config /path/to/applogger.conf --log-file ~/applogger.log >/dev/null 2>&1 &
```

`service install --dry-run` still shows what would be written. On an OS that is not
Linux, macOS or Windows, `service print` prints a ready-made command instead of a unit:

```sh
# App Logger cannot register itself with this system's service manager.
# Start it in the background (add the line to your init system or an
# '@reboot' crontab entry to start it at boot):
nohup /opt/applogger/runtime/bin/java -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 -jar /opt/applogger/lib/applogger.jar run --config /etc/applogger/applogger.conf --log-file /var/log/applogger/applogger.log >/dev/null 2>&1 &
```

## Where the logs go

App Logger's own log (start-up, warnings, scan problems) per mechanism:

| Mechanism | Location | Read it with |
|---|---|---|
| systemd system | journal | `journalctl -u applogger.service -n 50` |
| systemd user | journal | `journalctl --user-unit applogger.service -n 50` |
| launchd agent | `~/Library/Logs/AppLogger/<name>.log` | `tail -f` |
| launchd daemon | `/Library/Logs/AppLogger/<name>.log` | `sudo tail -f` |
| Windows user task | `%LOCALAPPDATA%\AppLogger\logs\<name>.log` | `Get-Content -Wait -Tail 50` |
| Windows system service or task | `%ProgramData%\AppLogger\logs\<name>.log` | `Get-Content -Wait -Tail 50`; also Event Viewer > System |

`service status` prints the right command for your installation. For more detail, set
`[log] level = debug` in the config and restart the service.

## Running several instances

Use `--name` to run independent instances side by side, each with its own config file
and port:

```sh
sudo applogger service install --scope system --name tomcat  --config /etc/applogger/tomcat.conf
sudo applogger service install --scope system --name billing --config /etc/applogger/billing.conf
applogger service status --scope system --name billing
```

| Name | systemd unit | launchd label | Windows service | Task |
|---|---|---|---|---|
| `applogger` (default) | `applogger.service` | `com.yarlis.applogger` | `AppLogger` | `\AppLogger\applogger` |
| `tomcat` | `tomcat.service` | `com.yarlis.applogger.tomcat` | `AppLogger-tomcat` | `\AppLogger\tomcat` |

On Linux the unit file is named after `--name` directly, so choose a name that does not
clash with another unit (for example `applogger-tomcat` rather than `tomcat`). Each
instance needs a different `[server] port`.

## Upgrading

The service definition points at the folder you installed from. With a fixed folder
(the one-line installer's, `/opt/applogger`, `C:\Program Files\App Logger`) the
shortest way is:

```sh
applogger upgrade      # macOS, Linux: replaces the install in place (sudo for a root-owned one)
applogger restart      # add --scope system for a system service
```

On Windows `applogger upgrade` prints the steps instead (stop, the PowerShell installer
line, start), because a running program cannot replace its own files there.

By hand, or when the new version goes into a new folder:

1. Unpack the new version (as root / from an elevated prompt for a system service).
2. Run `service install` again, with the same `--scope`, `--name`, `--config` and
   `--run-as`, using the **new** launcher. The definition is replaced and the service
   restarted.
3. Delete the old folder.

If you keep a fixed folder (such as `/opt/applogger` or `C:\Program Files\App Logger`),
replace its contents and run `applogger service restart` instead.

Upgrade regularly: release archives bundle a Java runtime that is frozen at release
time, so JDK security fixes arrive with new App Logger releases. With the plain JAR,
the service uses the Java you installed it with; keep that JDK patched.

## Uninstalling

```sh
applogger service uninstall                    # user scope
sudo applogger service uninstall --scope system
```

```powershell
& $al service uninstall --scope system         # elevated
```

The definition is removed and the service stopped. Your configuration file and App
Logger's log files are left in place.

## Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `systemd is not running on this machine…` | No systemd (container, OpenRC, WSL without systemd). | Use `service print` and adapt, or the `nohup` line. |
| User scope on Linux: "Failed to connect to bus" | No user service manager in this session (`su`, `sudo -u`, cron). | Log in directly, or `sudo loginctl enable-linger "$USER"` and `export XDG_RUNTIME_DIR=/run/user/$(id -u)`, then retry. App Logger prints this hint. |
| User service on Linux stops at logout | Lingering is off. | `sudo loginctl enable-linger <you>`. |
| `A system service needs root privileges` | `--scope system` without `sudo`. | Re-run with `sudo`, as printed. |
| `Refusing to install a system service: these files are not safe to run as root` | The runtime, JAR, config or a parent directory is not root-owned, is a symbolic link, or is writable by others. Typical: unpacked as a normal user, or config in a home directory. | Unpack as root under `/opt`, put the config in `/etc/applogger` (macOS: `/Library/Application Support/AppLogger`), or fix ownership as printed. `--force` only if you accept the risk. |
| `No config file found for a system service. It only uses --config, APPLOGGER_CONFIG, …` | The config is in `./applogger.conf` or your user config directory, which system scope never uses. | Copy it: `sudo install -m 600 -o root <file> /etc/applogger/applogger.conf`, or pass `--config`. |
| `Config file not found: … (from the APPLOGGER_CONFIG environment variable)` | `APPLOGGER_CONFIG` names a missing file. | Fix or unset the variable. |
| `--run-as needs --scope system on Linux or macOS…` | `--run-as` with user scope or on Windows. | A user service always runs as you; a Windows system service as LocalSystem. |
| Service with `--run-as` fails at start with a config or permission error | The account cannot read the root-owned config or the logs. | `sudo chown root:<group> <config> && sudo chmod 640 <config>`; grant read access to the logs. |
| Windows: `WARNING: … is outside Program Files and the Windows folder` | Install or config in a location other accounts may be able to modify. | Move to `C:\Program Files\App Logger`; check with the printed `icacls` command. |
| Windows: `WARNING: the config … is under C:\ProgramData, which Users can read` | Location-based; printed even after you restricted the file. | Restrict with the printed `icacls` command, or keep the config in `C:\Program Files\App Logger\conf` (and restrict it too if it holds a token). |
| Service starts, then fails repeatedly | Usually a config error, a port in use, or a moved install folder. | Read the service log (above). Run `applogger check --config <file>`. |
| Source is `missing` only under the service | `${VAR}` without fallback resolved differently, or the service account cannot see the path (network drives on Windows are per-user). | Use absolute paths or `${VAR:-default}`; use local paths for system services. |
| Source is `error: permission denied` only under the service | The service account cannot read the file. | Grant read access, or use another scope. |
| macOS: `Loading … into launchd` fails | Invalid plist or a stale job. | `plutil -lint <plist>`, then `launchctl print gui/$(id -u)/com.yarlis.applogger`. |
| Windows: `Service … is marked for deletion but still exists` | `services.msc` or Event Viewer holds a handle. | Close them, run the command again. |
| Windows: native mode refused | Running on Java 17–21. | Use the release archive (Java 25) or `--mode task`. |
| Windows: task shows a "Last Run Result" error | See the task in Task Scheduler (`taskschd.msc`) under `\AppLogger\`. | Read `%LOCALAPPDATA%` or `%ProgramData%` `\AppLogger\logs\<name>.log`. |

## How the native Windows service works

This section is for the curious; you do not need it to use App Logger.

**The problem.** A Windows service is a process started by the Service Control
Manager (SCM). Its main thread must call `StartServiceCtrlDispatcherW` within 30
seconds. That call connects to the SCM and only returns when the service has stopped.
The SCM then calls the service's `ServiceMain` function on a new thread, which must
register a control handler and report its state (`START_PENDING`, `RUNNING`,
`STOP_PENDING`, `STOPPED`) with `SetServiceStatus`. `java.exe` does none of this, so
`java -jar app.jar` registered as a service fails to start. The usual answer is a
third-party native wrapper (WinSW, NSSM, procrun). App Logger avoids shipping one: it
would be a native binary to maintain, update and justify to security reviewers.

**The answer: FFM.** Java 22 made the Foreign Function & Memory API (JEP 454) a
standard feature. It lets Java code call C functions in a DLL and pass Java methods as
C callbacks ("upcall stubs"), with no JNI and no C compiler. App Logger's
`NativeServiceHost` (in `src/main/java22`) does the following:

1. Looks up `StartServiceCtrlDispatcherW`, `RegisterServiceCtrlHandlerExW` and
   `SetServiceStatus` in `Advapi32.dll`.
2. Builds the `SERVICE_TABLE_ENTRYW` table in native memory: the service name and an
   upcall stub for `ServiceMain`.
3. Calls `StartServiceCtrlDispatcherW` from the main thread, which blocks.
4. In `ServiceMain` (a thread the JVM attaches automatically): registers the control
   handler (another upcall stub), reports `START_PENDING` with a 30 s wait hint,
   starts App Logger (`App.start(config)`), reports `RUNNING` and accepts stop and
   shutdown.
5. On stop or shutdown: the handler reports `STOP_PENDING`, App Logger is closed, and
   `STOPPED` is reported. A start failure is reported as `STOPPED` with a
   service-specific exit code; with `sc.exe failureflag 1` set at install, the SCM's
   recovery actions restart the service after that too. If the control handler cannot
   be registered, the process exits at once instead of waiting for the SCM's start
   timeout, and no status is reported after `STOPPED`.

The service's command line is the hidden command
`service run-native --name <service> --config <file> --log-file <file>`, with
`--enable-native-access=ALL-UNNAMED` so the JVM allows the native calls without a
warning.

**Java 17 compatibility.** The JAR is a multi-release JAR (JEP 238). The FFM class
lives in `META-INF/versions/22/`, so only Java 22+ loads it. Java 17–21 load a stub
with the same API whose `isSupported()` returns `false`, and the service code falls
back to Task Scheduler. Started by hand, `service run-native` explains that it is meant
for the SCM and exits.
