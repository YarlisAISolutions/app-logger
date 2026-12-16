# CLAUDE.md — working on App Logger

App Logger tails the last N lines of any application's log files on a schedule and
serves them over HTTP. Pure Java, zero dependencies. Read `docs/SPEC.md` before
changing behaviour — it is the contract; update it in the same PR as the code.

## Non-negotiables

- **No dependencies.** Runtime, build and tests use the JDK only (`java.base`,
  `jdk.httpserver`, `jdk.charsets`). Do not add Maven, Gradle, JUnit or any library.
- **Java 17 baseline.** `src/main/java` compiles with `--release 17`. Java 22+ code
  (the Windows service host, FFM) lives only in `src/main/java22` and must have a
  Java 17 fallback class with the same public API in `src/main/java`.
- **Every OS.** Code and tests must pass on Windows, macOS and Linux, x64 and arm64.
  No hard-coded separators or line endings; paths with spaces and backslashes work.
- **Secure by default.** Loopback bind, token for anything else, HTTP clients never
  choose a filesystem path, log content is always treated as untrusted text.
- **Bounded.** Never read a whole log file; respect `max-scan-bytes`,
  `max-line-length`, `lines`.

## Build and test

```
java build/Build.java                 # clean, compile, jar, test
java build/Build.java test --tests Tail   # run tests whose Class.method contains "Tail"
java build/Build.java dist            # bundled-runtime archive for this OS/arch
```

Compilation uses `-Xlint:all -Werror`: warnings fail the build.
Tests use the in-repo test kit (`src/test/java/.../testkit`): classes named `*Test`,
methods annotated `@Test`, assertions from `Assert`, temp files from `Temp`.

## Conventions

- Branch + pull request for every change; Conventional Commits (`feat:`, `fix:`,
  `docs:`, `build:`, `ci:`, `test:`, `refactor:`). Never push to `main` directly.
- Diagnostics go through `util.Log`. `System.out` is only for CLI command output.
- New config keys: add to `docs/SPEC.md` §3, the parser, `conf/applogger.conf.example`,
  the README reference table and a test.
- New HTTP routes: add to `docs/SPEC.md` §6, the router, `docs/API.md` and a test.
- CLI, config or API changes: update the agent skill in `skills/app-logger` in the same
  PR. It is what AI coding agents read, and the build bundles it into the JAR.
- Installers: `install.sh` stays POSIX `sh` (shellcheck runs in CI), `install.ps1`
  stays compatible with Windows PowerShell 5.1, and `ci/e2e-install.*` stay green.
- `AGENTS.md` is this file for other coding agents. Keep the two identical below the
  title line (a test checks it).
- Service changes must keep the pure renderers (`SystemdUnit`, `LaunchdPlist`,
  `WindowsTaskXml`, `WindowsServiceScript`) unit-testable on every OS, and the CI
  end-to-end scripts in `ci/` green on all six runners.
- Version lives in the `VERSION` file; `.claude-plugin/plugin.json` and
  `npm/package.json` carry the same number (a test checks it). Releases are cut by
  pushing a `vX.Y.Z` tag.
- `npm/` is the `npx` launcher: plain Node.js, no npm dependencies, tested with
  `node --test` in `npm/`. It is one more way in; the Java build and tests never need Node.

## Layout

```
build/Build.java          JDK-only build
src/main/java             application (Java 17)
src/main/java22           Java 22+ overlay (multi-release JAR)
src/main/resources        dashboard assets
src/test/java             tests + test kit
src/dist                  launchers and example config for release archives
skills/app-logger         agent skill (SKILL.md + references), bundled into the JAR
install.sh, install.ps1   one-line installers (macOS/Linux, Windows)
npm/                      npx launcher (@app-logger/app-logger), no dependencies
.claude-plugin/           Claude Code plugin and marketplace manifests
ci/                       smoke, installer and service end-to-end scripts
brand/                    logo and brand guide
docs/                     spec, research, guides
```
