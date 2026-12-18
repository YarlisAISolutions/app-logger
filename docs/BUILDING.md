# Building App Logger

A JDK is the only tool. No Maven, no Gradle, no downloads. The build is one Java
file, `build/Build.java`, which the JDK runs straight from source.

## Requirements

| What | Version |
|---|---|
| JDK (to build) | 17 or newer. Releases are built with **25**. |
| `git` | optional, records the commit id in the build |
| `bash`, `curl` | only for `ci/smoke.sh` |

Use a full JDK, not a JRE: the build needs `javac`, `jar`, `jdeps` and `jlink`.
On Linux, `jlink --strip-debug` also strips native symbols with `objcopy`
(binutils). When `objcopy` is missing the build strips only Java debug
attributes and says so.

## Quick start

```sh
java build/Build.java              # clean, compile, jar, test
java build/Build.java all dist     # ... plus the distribution with a bundled runtime
java build/Build.java help         # targets and options
```

Works the same on Windows (`java build\Build.java all dist`), macOS and Linux.
Run it from anywhere: the project root is the parent of `build/`, or pass
`--project <dir>`.

## Targets

Targets run in dependency order, whatever order you type them in.

| Target | Does | Needs |
|---|---|---|
| `clean` | deletes `out/` | |
| `compile` | `javac --release 17 -Xlint:all -Werror` → `out/classes`, copies `src/main/resources`, writes `version.properties`. On JDK 22+ also compiles `src/main/java22` with `--release 22` → `out/classes-22`. | |
| `jar` | `out/applogger.jar`, a multi-release JAR (`META-INF/versions/22` when `out/classes-22` exists) | compile |
| `test` | compiles `src/test/java` → `out/test-classes`, then runs `TestMain` in a forked JVM with `out/applogger.jar` on the class path | jar |
| `dist` | jlink runtime + `out/dist/applogger-<version>-<os>-<arch>/` + archive + `.sha256` | jar |
| `all` | `clean compile jar test` (the default) | |

Warnings are errors in main sources. Test sources are compiled with
`-Xlint:all` too, but warnings there do not fail the build.

### Options

| Option | Meaning |
|---|---|
| `--project <dir>` | project root |
| `--tests <filter>` | run only tests whose `Class.method` contains the filter (case-insensitive; comma-separated for several) |
| `--test-java <java-home>` | run the tests on another Java, e.g. a JDK 17 |

```sh
java build/Build.java test --tests TailReader
java build/Build.java test --test-java /usr/lib/jvm/temurin-17-jdk
```

The tests run against the JAR, not the classes directory, so on Java 22+ the
multi-release overlay is what gets tested. `--enable-native-access=ALL-UNNAMED`
is passed to the test JVM when it is Java 22 or newer.

### Environment

| Variable | Effect |
|---|---|
| `SOURCE_DATE_EPOCH` | build timestamp (seconds since 1970) for `version.properties`, JAR entries (JDK 19+) and `.tar.gz`/`.zip` entries |
| `GITHUB_SHA` | commit id recorded in `version.properties` (first 12 characters); otherwise `git rev-parse`, else `unknown` |
| `CLASSPATH` | not used: `javac` and the test JVM get their class path from the build, so a machine-wide `CLASSPATH` (some installers set one, and its entries go stale) cannot change or break the build. The build prints a note when one is set. |

## Outputs

```
out/
├─ classes/                 main classes + resources + version.properties
│                            + the agent skill (com/yarlis/applogger/skill/)
├─ classes-22/              Java 22 overlay (JDK 22+ only)
├─ test-classes/
├─ applogger.jar            runs on any Java 17+: java -jar out/applogger.jar
└─ dist/
   ├─ applogger-<version>-<os>-<arch>/
   │  ├─ bin/applogger            POSIX sh launcher
   │  ├─ bin/applogger.bat        Windows launcher
   │  ├─ lib/applogger.jar
   │  ├─ runtime/                 jlink image: java.base, jdk.httpserver, jdk.charsets
   │  ├─ conf/applogger.conf.example
   │  └─ LICENSE, NOTICE, README.md
   ├─ applogger-<version>-<os>-<arch>.tar.gz   (.zip on Windows)
   └─ applogger-<version>-<os>-<arch>.tar.gz.sha256
```

`<os>` is `linux`, `macos` or `windows`; `<arch>` is `x64` or `arm64`. The
archive is always built for the machine the build runs on: build on each
platform to get each archive (CI does this).

`compile` also copies the agent skill from `skills/app-logger` into the classes
directory (`com/yarlis/applogger/skill/app-logger/…`) and writes an `index.txt`
that lists its files, so `applogger skill install` can write the skill without a
network. A missing `skills/app-logger/SKILL.md` fails the build.

Before linking, `dist` runs `jdeps --print-module-deps` on the JAR and fails if
the code needs a JDK module outside the three in the runtime. On JDKs without a
`jmods` directory (Temurin 24+), jlink links from the JDK's own run-time image.

### Archives

The build writes both archive formats itself, in Java; no system `tar` or `zip`
is needed. The `.tar.gz` (Linux, macOS) is a plain ustar archive in which:

- every entry is owned by `0:0` with no user or group names, so `sudo tar xzf`
  gives root-owned files, never files owned by the account that built them;
- modes are `0755` for directories and for files that are executable on disk
  (`bin/applogger`, `runtime/bin/*`, `runtime/lib/jspawnhelper`), `0644` for
  everything else;
- the runtime's symbolic links (under `runtime/legal/`) stay links;
- entries are sorted, share one timestamp (`SOURCE_DATE_EPOCH`, else the build
  time) and the gzip header has no timestamp, so with `SOURCE_DATE_EPOCH` set two
  builds of the same commit produce byte-identical archives.

A path longer than the ustar limits (100 bytes, or 255 split at a `/`), a link
target over 100 bytes or a file over 8 GiB fails the build. The Windows `.zip`
carries no ownership.

## Launchers

`bin/applogger` (POSIX `sh`) and `bin/applogger.bat` pick Java in this order:
the bundled `runtime/`, then `JAVA_HOME`, then `java` on the `PATH`. Both run

```
java -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 $APPLOGGER_JAVA_OPTS -jar lib/applogger.jar <args>
```

Set `APPLOGGER_JAVA_OPTS` for extra JVM options. The POSIX launcher follows
symlinks, so `ln -s /opt/applogger/bin/applogger /usr/local/bin/applogger`
works. Both handle install paths with spaces (and parentheses on Windows).

## Smoke tests

After `dist`, test the distribution as a user would get it:

```sh
ci/smoke.sh out/dist/applogger-0.2.0-linux-x64
```

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File ci\smoke.ps1 -DistDir out\dist\applogger-0.2.0-windows-x64
```

They copy the distribution to a path with a space, run it with no `JAVA_HOME`
and no `java` on the `PATH` (proving the bundled runtime is used), run `version`
and `check`, start `run` on port 18766 (`SMOKE_PORT` to change), check health,
the last 5 lines of a source, pick-up of an appended line, the dashboard and a
404, then stop it and check the port is released. Set `APPLOGGER_DIAG_DIR` to
keep the app output on failure.

The service end-to-end scripts (`ci/e2e-service.sh`, `ci/e2e-service.ps1`)
install, exercise and remove the real OS service; they need root/admin rights
for `system` scope.

The installer end-to-end scripts test `install.sh` and `install.ps1` against the
archive you just built:

```sh
ci/e2e-install.sh out/dist/applogger-0.2.0-linux-x64
```

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File ci\e2e-install.ps1 -DistDir out\dist\applogger-0.2.0-windows-x64
```

They build a copy of the release layout in a temporary directory
(`latest/download/SHA256SUMS`, `download/v<version>/…`) and install from it into
temporary directories with a space in the path: from the local copy, over HTTP
(served by the JDK's `jwebserver` on port 18791, `INSTALL_E2E_PORT` to change; with
curl and with wget where present), piped like the documented one-liner, and offline
from the archive. They also check an upgrade, a pinned version, the `PATH` line in the
start-up file of zsh, bash, fish and plain `sh` (in a home directory of their own),
and that a missing
release, a damaged download, a hostile `SHA256SUMS` and a foreign directory change
nothing. The Windows script also checks that a running App Logger is not replaced
and, on CI only, the user `PATH` update. Nothing outside the temporary directory is
touched (on CI the Windows script restores the user `PATH`).

## Docker

```sh
docker build -t applogger .
docker run -d -p 127.0.0.1:8765:8765 \
  -v /var/log/myapp:/logs:ro \
  -v "$PWD/applogger.conf:/etc/applogger/applogger.conf:ro" \
  applogger
```

The image is built with the same `Build.java` on `eclipse-temurin:25-jdk` and
runs the distribution (with its bundled runtime) on `debian:stable-slim` as a
non-root user. Inside a container the config needs `host = 0.0.0.0` and a
`token` to be reachable through the published port. The image's `HEALTHCHECK`
calls `/api/v1/health` on port 8765.

## Continuous integration

`.github/workflows/ci.yml` runs on pushes to `main`, pull requests and manual
dispatch:

| Job | What |
|---|---|
| `build` | Linux x64/arm64, macOS arm64/x64, Windows x64/arm64: `java build/Build.java all dist`, smoke test, installer end-to-end test (on Windows under PowerShell 5.1 and 7), service end-to-end tests (system and user scope; on Windows native service, Task Scheduler and user), uploads the archive as `applogger-<os>-<arch>` |
| `compat` | Linux/Windows/macOS × Java 17 and 21: builds with 25, runs the tests on the older Java |
| `docker` | builds the image, runs it against a mounted log, checks health, auth and the source text |
| `lint` | `shellcheck` on `install.sh` and the launcher as POSIX `sh`, and on the `ci/*.sh` scripts |
| `ci-ok` | succeeds only if all of the above did; use it as the single required check |

Builds use Eclipse Temurin 25, except Windows on Arm, which uses Azul Zulu 25
because Temurin publishes no Windows aarch64 JDK 25.

## Releasing

1. Set the new version in `VERSION` (e.g. `0.2.0`, or `0.2.0-rc.1` for a pre-release) and in
   `.claude-plugin/plugin.json` (a test fails when they differ), and merge it to `main`.
2. Tag that commit and push the tag:

   ```sh
   git tag v0.2.0
   git push origin v0.2.0
   ```

`.github/workflows/release.yml` then checks that the tagged commit is on `main`
and that the tag matches `VERSION`,
builds and smoke-tests the six archives (with `SOURCE_DATE_EPOCH` set to the
commit time), runs the installer end-to-end test on each, and creates the GitHub Release with the archives, their `.sha256`
files, a combined `SHA256SUMS` and the plain `applogger-<version>.jar` (runs on
any Java 17+). Versions containing `-` are published as pre-releases. Release
notes are generated from the merged pull requests. Its last job publishes the npx
launcher `@app-logger/app-logger` to npm with trusted publishing; see
[npm/README.md](../npm/README.md#for-the-maintainer-publishing).

The one-line installers read `SHA256SUMS` of the latest release to learn the version
and the checksum, so the archive names and that file must keep their form
(`applogger-<version>-<os>-<arch>.tar.gz|.zip`, `<sha256>  <name>` per line). A
pre-release is not "latest": the installers get it only with `--version`.
After publishing, run each one-liner once on a real machine.

## Verify a release

Download the archive, its `.sha256` (or the combined `SHA256SUMS`) and check it:

```sh
sha256sum -c applogger-0.2.0-linux-x64.tar.gz.sha256          # Linux
shasum -a 256 -c applogger-0.2.0-macos-arm64.tar.gz.sha256    # macOS
sha256sum -c --ignore-missing SHA256SUMS                      # several at once
```

```powershell
(Get-FileHash applogger-0.2.0-windows-x64.zip -Algorithm SHA256).Hash   # compare with the .sha256 file
```

The `.tar.gz` lists every entry as `0/0` and extracts root-owned:

```sh
tar -tvzf applogger-0.2.0-linux-x64.tar.gz | awk '$2 != "0/0"'   # prints nothing
sudo tar -xzf applogger-0.2.0-linux-x64.tar.gz -C /opt
sudo find /opt/applogger-0.2.0-linux-x64 ! -uid 0                # prints nothing
```

Releases are only published from tags on commits that are already on `main`.

## Compiling by hand

For quick experiments without the build (write outputs outside the repository):

```sh
javac --release 17 -Xlint:all -d /tmp/al/classes $(find src/main/java -name '*.java')
cp -r src/main/resources/. /tmp/al/classes/
javac --release 17 -cp /tmp/al/classes -d /tmp/al/test $(find src/test/java -name '*.java')
java -cp /tmp/al/classes:/tmp/al/test com.yarlis.applogger.testkit.TestMain [filter]
```
