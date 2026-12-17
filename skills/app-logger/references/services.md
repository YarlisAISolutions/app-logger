# Running App Logger as a background service

`applogger service` installs and controls an OS service, so App Logger starts by
itself and keeps running. Ask the user before installing one.

```text
applogger service install   [--scope user|system] [--name NAME] [--config FILE]
                            [--start always|on-demand|scheduled] [--window HH:MM-HH:MM] [--days LIST]
applogger service uninstall [--scope user|system] [--name NAME]
applogger service start | stop | restart | status   [--scope …] [--name NAME]
applogger service print     [--scope …] [--name NAME] [--config FILE]
applogger start | stop | restart   [--scope …] [--name NAME]    # short for service start | stop | restart
```

| Option | Meaning |
|---|---|
| `--scope user` | Default. Runs as the current user and starts at login. No admin rights. |
| `--scope system` | Starts at boot. Needs root (`sudo`) or an elevated Windows prompt. |
| `--name NAME` | Service name, default `applogger`. Use it to run several instances. |
| `--config FILE` | Config file for `install` and `print`. Give a full path. |
| `--start always` | Default. Starts at boot or login, is started by `install`, restarted if it stops. |
| `--start on-demand` | Registered only. Runs after `applogger service start` until `stop` or a machine restart. |
| `--start scheduled` | Runs inside `--window HH:MM-HH:MM` (local time; `22:00-06:00` ends the next day) on `--days` (`mon-fri`, `mon,wed`, default `daily`), then exits by itself. After `stop`, macOS skips window starts until `start`, a boot or a login. |
| `--mode auto\|native\|task` | Windows only: a native Windows service (system scope) or a Task Scheduler task. |
| `--run-as USER[:GROUP]` | Linux/macOS system scope: run as this account instead of root. |
| `--dry-run` | With `install`: show what would be done, change nothing. |

`status` exit codes: `0` running, `3` stopped, `4` not installed.

## What each OS uses

| OS | User scope | System scope |
|---|---|---|
| Linux | systemd user unit (`systemctl --user`) | systemd system unit |
| macOS | launchd agent (`~/Library/LaunchAgents`) | launchd daemon (`/Library/LaunchDaemons`) |
| Windows | Task Scheduler task at logon | Native Windows service, or a Task Scheduler task at startup |

## Recommended sequence

```sh
applogger check --config /full/path/applogger.conf      # config is valid
applogger service print --config /full/path/applogger.conf   # show the definition
applogger service install --config /full/path/applogger.conf
applogger service status
curl -s http://127.0.0.1:8765/api/v1/health
```

## Things to know

- Ask the user which start mode they want when they say "only when I need it"
  (`on-demand`) or name hours (`scheduled`). `install` prints a `Starts:` line;
  read it back to them.
- `status` exit code `3` is the normal state of an on-demand service that nobody
  started and of a scheduled service outside its window. It is not a failure.
- On Windows a scheduled system service is a Task Scheduler task; do not add
  `--mode native`.

- A system-scope service runs as root (or LocalSystem). It only uses a config from
  `--config`, `APPLOGGER_CONFIG`, the system config directory or the install
  directory, never `./applogger.conf` or a user's home.
- On Linux and macOS, a system-scope install refuses to run files that a non-root
  user could change (the install directory and the config must be root-owned and
  not group- or world-writable). Fix the ownership instead of using `--force`.
- For a system-wide install, run the installer as root into a root-owned directory,
  for example `--dir /opt/applogger --bin-dir /usr/local/bin`.
- On Linux, a user service stops at logout unless lingering is enabled:
  `loginctl enable-linger "$USER"`.
- The service reads the log files with the rights of the account it runs as. A
  source that is `ok` in your shell but `error: permission denied` in the service
  is an account difference.
- `status` prints where the service writes its own log.
