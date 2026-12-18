# @app-logger/app-logger

Run [App Logger](https://github.com/YarlisAISolutions/app-logger) with `npx`.

App Logger tails the last N lines of any application's log files on a schedule and serves them over HTTP. It is a Java program with no dependencies. This package is a small launcher for machines that already have Node.js: it installs the App Logger release archive, which bundles its own Java runtime, and runs it.

You do not need Node.js to use App Logger. The release archive, the plain JAR and the one-line installers (`install.sh`, `install.ps1`) work without it. See the [Quick start](https://github.com/YarlisAISolutions/app-logger#quick-start).

## Usage

```sh
npx @app-logger/app-logger <any applogger arguments>
```

```sh
npx @app-logger/app-logger version
npx @app-logger/app-logger setup
npx @app-logger/app-logger run --file /var/log/app.log
npx @app-logger/app-logger service install --config /full/path/applogger.conf
```

Every argument goes to App Logger unchanged. The launcher has no options of its own; it is configured with the environment variables below. Standard input, output and the exit code are App Logger's.

Needs Node.js 18 or newer, and the `tar` program (part of macOS, of every common Linux distribution, and of Windows 10 version 1803 and later). Supported: Linux (glibc), macOS and Windows, on x64 and arm64. The package has no npm dependencies and no install scripts.

## What happens

**First run.** The launcher:

1. Picks the archive for your OS and CPU, for the release with the same version as this package: `applogger-<version>-<os>-<arch>.tar.gz` (`.zip` on Windows).
2. Downloads the release's `SHA256SUMS` and then the archive from the project's [GitHub releases](https://github.com/YarlisAISolutions/app-logger/releases), over https. Redirects are followed only to https addresses.
3. Checks the archive's SHA-256 against `SHA256SUMS` and stops on a mismatch. This catches a damaged or swapped download. It cannot prove who built the release, because the checksums come from the same place as the archive.
4. Lists the archive's entries and refuses the archive if a name is absolute or contains `..`. Then it unpacks into a temporary directory next to the install directory and refuses it if a symbolic link points outside.
5. Runs the new copy once (`applogger version`). A build that does not run on this machine is never installed.
6. Renames the unpacked directory into place. A failed install leaves nothing behind.
7. Prints the environment set-up for your OS and shell, ready to copy: see [Set up your environment](#set-up-your-environment).
8. Runs App Logger with your arguments.

**Later runs.** The install is reused and nothing is downloaded. The launcher prints nothing of its own.

**Another version is installed.** An older install is replaced with this package's version; a `conf/applogger.conf` in the install directory is kept. If App Logger runs as a service, restart it afterwards (`applogger service restart`). If the upgrade fails (App Logger is running on Windows, there is no network, the release is missing), the launcher says so and runs the installed version, so `service stop` still works; with `APPLOGGER_VERSION` set it stops instead. A newer install is used as it is: the launcher never downgrades, unless you ask for a version with `APPLOGGER_VERSION`.

The launcher writes its own messages to standard error, so standard output holds only what App Logger wrote.

## Where it installs

The same per-user directory, with the same layout, as `install.sh` and `install.ps1`:

| OS | Install directory |
|---|---|
| macOS, Linux | `~/.local/share/applogger` |
| Windows | `%LOCALAPPDATA%\Programs\AppLogger` |

It is not installed into the npx cache. `applogger service install` writes absolute paths into the service definition, and the npx cache is temporary, so a service must not point into it. With a fixed directory, a service installed through `npx` keeps working after the cache is cleared, and the installers and `npx` share one install.

Differences from the installers:

- The launcher does not create the `~/.local/bin/applogger` link and does not change your `PATH` or your shell start-up file. After the first install it prints the lines to do that yourself ([Set up your environment](#set-up-your-environment)); or run the installer once, which does it for you and upgrades the same directory.
- Plain `http://` release mirrors are refused.
- It installs this package's version, not the latest release.
- It adds one small file to the install directory, `.applogger-npx.json`. It records the installed version so that later runs do not have to start Java to ask.

## Environment variables

The same names as the installers use.

| Variable | Meaning |
|---|---|
| `APPLOGGER_VERSION` | Install this release (for example `0.2.0`) instead of the package's version. Replaces another installed version, older or newer. |
| `APPLOGGER_INSTALL_DIR` | Install directory. It must be a directory of its own: empty, absent, or an earlier App Logger. |
| `APPLOGGER_BASE_URL` | A release mirror: an `https` URL, or a local directory laid out like the releases page (`download/v<version>/SHA256SUMS` and the archive next to it). A `file://` URL also names a local directory. |

`APPLOGGER_BIN_DIR` and `APPLOGGER_NO_PATH_UPDATE` have no effect: the launcher makes no command link and never changes the `PATH`.

Behind a proxy: recent Node.js versions use `HTTPS_PROXY` when `NODE_USE_ENV_PROXY=1` is set (see the Node.js documentation for your version). Otherwise, download the release files yourself and point `APPLOGGER_BASE_URL` at the directory.

## Set up your environment

After the first install the launcher prints, on standard error, the lines for your OS and shell with the real install directory filled in and a freshly generated token: bash or zsh (`export`, for `~/.zshrc`, `~/.bashrc` or `~/.profile`, chosen from `$SHELL`), fish, or on Windows PowerShell (user scope, persistent) and Command Prompt (this window). It only prints them; nothing is changed until you paste them. An upgrade, a later run and a run with `CI` set do not print them.

The `APPLOGGER_TOKEN` line is commented out on purpose. Once the variable is set, `applogger run` asks for the token on every request, also from this machine: the dashboard prompts for it and a plain `curl http://127.0.0.1:8765/...` gets a 401. Set it only when App Logger listens beyond this machine.

The same lines with the default install directory:

```sh
# macOS / Linux, bash or zsh: add to ~/.zshrc or ~/.bashrc
export PATH="$HOME/.local/share/applogger/bin:$PATH"
# export APPLOGGER_TOKEN='paste-a-long-random-token'  # only when listening beyond this machine
export APPLOGGER_JAVA_OPTS='-Xmx512m'                 # optional: more heap
```

```fish
# fish: add to ~/.config/fish/config.fish
fish_add_path ~/.local/share/applogger/bin
# set -gx APPLOGGER_TOKEN 'paste-a-long-random-token'
set -gx APPLOGGER_JAVA_OPTS '-Xmx512m'
```

```powershell
# Windows PowerShell: sets them for your user; open a new terminal afterwards
$k = [Microsoft.Win32.Registry]::CurrentUser.OpenSubKey('Environment', $true)
$k.SetValue('Path', [string]$k.GetValue('Path', '', 'DoNotExpandEnvironmentNames') + ';' + "$env:LOCALAPPDATA\Programs\AppLogger\bin", 'ExpandString')
[Environment]::SetEnvironmentVariable('APPLOGGER_INSTALL_NOTIFY', $null, 'User')   # tells running programs about the change
# [Environment]::SetEnvironmentVariable('APPLOGGER_TOKEN', 'paste-a-long-random-token', 'User')
[Environment]::SetEnvironmentVariable('APPLOGGER_JAVA_OPTS', '-Xmx512m', 'User')
```

```bat
:: Windows Command Prompt: this window only
set "PATH=%LOCALAPPDATA%\Programs\AppLogger\bin;%PATH%"
rem set "APPLOGGER_TOKEN=paste-a-long-random-token"
set "APPLOGGER_JAVA_OPTS=-Xmx512m"
```

| Variable | Suggested value | What it does |
|---|---|---|
| `PATH` | `<install>/bin` added | Runs `applogger` without `npx`. |
| `APPLOGGER_TOKEN` | a random string of 32 or more characters | The token `applogger run` uses when `--token` is not given. Once set, every request needs it, from this machine too. Needed only when App Logger listens beyond this machine. Keep it secret. |
| `APPLOGGER_JAVA_OPTS` | `-Xmx512m` | Extra options for the bundled Java, here a larger heap. |
| `APPLOGGER_CONFIG` | your config file, for example `~/.config/applogger/applogger.conf` | Only to use a config file in a place App Logger does not look by itself. The file must exist: a missing one is an error. |

Generate a token with `node -e "console.log(require('crypto').randomBytes(24).toString('base64url'))"`, or let `applogger setup` make one.

## Errors

The launcher exits with code 1 and a message on standard error when:

- **The release does not exist.** The message names the URL it looked for and the releases page. This also happens when this package is newer than the newest GitHub release.
- **The release has no build for your OS or CPU**, or the OS or CPU is not supported at all (for example Alpine Linux, which uses musl). With Java 17 or newer you can run the plain JAR instead.
- **There is no network connection**, or the server answers with an error.
- **The checksum does not match.** Nothing is installed.
- **`tar` is not found.**
- **The install directory holds something else.** Nothing in it is touched.

## Windows notes

App Logger's Windows launcher is a batch file (`bin\applogger.bat`). Node.js does not start batch files directly (see CVE-2024-27980), so the launcher starts `cmd.exe` itself, with a command line it builds: each argument is quoted for the program that finally receives it, and every character that `cmd.exe` treats specially is escaped. It does not use `shell: true`.

- An argument that contains a line break is refused. A batch file cannot receive one.
- An argument of the unusual form `%NAME:text=other%`, where `NAME` is an environment variable that exists, may be changed by `cmd.exe`. Plain `%NAME%` and `%` are passed unchanged.
- Ctrl+C reaches App Logger directly from the console. `cmd.exe` may then ask "Terminate batch job (Y/N)?", as it does when you run `applogger.bat` yourself.

On macOS and Linux, `bin/applogger` is started directly with the argument array, and SIGINT, SIGTERM and SIGHUP are passed on to it.

## Design: why the launcher unpacks the archive itself

The launcher could have run `install.sh` or `install.ps1` instead. It does not, for these reasons:

- The installers are not part of a release. They would have to be copied into this package, where they can drift from the originals, or downloaded and run without a checksum.
- They also change the `PATH`, edit shell start-up files and print next steps for a command the `npx` user did not ask for.
- `install.ps1` would need PowerShell to be started from Node.js, with its own quoting rules.
- The steps that matter (pick the archive, verify the checksum, unpack next to the install directory, check that it runs, rename into place, keep the old version when anything fails) are small, and in Node.js they are covered by tests that run on every OS without a network.

The launcher uses the system `tar` to unpack. On Windows it calls `%SystemRoot%\System32\tar.exe` by its full path; that `tar` also reads `.zip`.

## Uninstall

1. If you installed a service: `npx @app-logger/app-logger service uninstall`.
2. Delete the install directory (`~/.local/share/applogger`, or `%LOCALAPPDATA%\Programs\AppLogger` on Windows).
3. Optional: `npm cache clean --force` clears the npx cache, which holds this launcher.

The launcher creates nothing else.

## Tests

```sh
cd npm
node --test
```

The tests use Node's built-in test runner and no network. They build a small stand-in release in a temporary directory, install it through the real launcher and run it. CI runs them on Linux, macOS and Windows.

## For the maintainer: publishing

The Release workflow (`.github/workflows/release.yml`) publishes the package. Its `npm` job runs after the GitHub Release exists, because the launcher installs the release with its own version number. It tests the launcher, then runs `npm publish --provenance` with npm trusted publishing (OIDC): no npm token is stored anywhere, so none can expire or leak. A version that is already on npm is skipped. A pre-release (a version with `-`) goes to the `next` dist-tag, not `latest`.

The unscoped name `app-logger` belongs to an unrelated package, so this one lives in the `@app-logger` npm organisation. Without a published version, `npx @app-logger/app-logger` fails with npm's "404 Not Found"; the launcher can still be run from a checkout with `node npm/bin/applogger.js <arguments>`.

The package version must equal the repository's `VERSION` file. A test checks it, and `npm pack` and `npm publish` refuse to run when they differ.

One-time setup, by an owner of the `@app-logger` organisation on npmjs.com: open `@app-logger/app-logger`, *Settings*, *Trusted publisher*, choose GitHub Actions, and enter organisation `YarlisAISolutions`, repository `app-logger`, workflow `release.yml`, no environment. Under *Allowed actions*, enable direct publishing with `npm publish` (new trusted publishers allow only `npm stage publish` by default, which causes `npm publish` in this workflow to fail). Then, under *Publishing access*, choose "Require two-factor authentication and disallow tokens".

Before tagging, check what would be published:

```sh
cd npm
node --test
npm pack --dry-run
```

The list must hold `bin/`, `lib/`, `package.json`, `README.md`, `LICENSE` and `NOTICE`, and nothing else. `LICENSE` and `NOTICE` are copied from the repository root when the package is packed.

After the workflow finishes, check the launcher against the real release, into a scratch directory:

```sh
APPLOGGER_INSTALL_DIR=/tmp/applogger-check npx @app-logger/app-logger version
```

For the next release, change the version in `VERSION`, `.claude-plugin/plugin.json` and `npm/package.json` together.
