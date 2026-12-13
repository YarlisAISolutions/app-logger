# Contributing to App Logger

Thank you for helping. This guide covers everything you need: a JDK, the build, the
rules, and the pull request flow.

## Prerequisites

A JDK, version 17 or newer. Nothing else: no Maven, no Gradle, no Node.js, no
downloads. JDK 25 is what CI and releases use, and the only way to compile and test the
Java 22 overlay (the native Windows service host).

Optional: `git`, and `bash` and `curl` for `ci/smoke.sh`.

## Build and test

```sh
java build/Build.java                       # clean, compile, jar, test
java build/Build.java test --tests Tail     # only tests whose Class.method contains "Tail"
java build/Build.java test --tests Glob,PathResolver
java build/Build.java all dist              # plus the release archive for this OS/CPU
java build/Build.java test --test-java /path/to/jdk-17   # run the tests on another Java
```

On Windows, write `java build\Build.java …`.

- Compilation uses `-Xlint:all -Werror`: a warning in main sources fails the build.
- Tests run against `out/applogger.jar`, so on JDK 22+ the multi-release overlay is
  what gets tested.
- `dist` builds `out/dist/applogger-<version>-<os>-<arch>/` with a `jlink` runtime.
  Check it like a user would: `ci/smoke.sh out/dist/applogger-0.1.0-linux-x64`, or
  `ci\smoke.ps1 -DistDir …` on Windows.

Details: [docs/BUILDING.md](docs/BUILDING.md). How the code fits together:
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## The rules

These are not negotiable; reviews check them.

1. **Zero dependencies.** Runtime, build and tests use only `java.base`,
   `jdk.httpserver` and `jdk.charsets`. Do not add a library, a build tool, JUnit or a
   logging framework.
2. **Java 17 baseline.** `src/main/java` compiles with `--release 17`. Records, text
   blocks, switch expressions and `instanceof` patterns are fine; preview features are
   not. Java 22+ code goes only in `src/main/java22` and needs a Java 17 fallback
   class with the same public API in `src/main/java`.
3. **Every OS.** Code and tests must pass on Windows, macOS and Linux, x64 and arm64.
   No hard-coded `/`, `\` or line endings. Paths with spaces and backslashes must work.
4. **Secure by default.** Loopback bind, token for anything else, HTTP clients never
   choose a filesystem path, log content is always untrusted text.
5. **Bounded.** Never read a whole log file. Respect `max-scan-bytes`,
   `max-line-length` and `lines`.
6. **The spec is the contract.** [docs/SPEC.md](docs/SPEC.md) describes the behaviour.
   A change in behaviour updates the spec in the same pull request.
7. **Diagnostics go through `util.Log`.** `System.out` is only for CLI command output.

## The test kit in a nutshell

The project has its own small test framework in
`src/test/java/com/yarlis/applogger/testkit`:

- Test classes are named `*Test`, live in the same package as the code under test, and
  have a public no-arg constructor.
- Test methods are annotated `@Test` and run on a fresh instance each, with a 60 s
  timeout.
- Assertions come from `Assert` (`eq`, `isTrue`, `contains`, `throwsType`, …).
- `Assume.that(condition, reason)` skips a test where it cannot apply (for example a
  Windows-only path rule).
- `Temp.dir()` and `Temp.file(…)` give temporary files that are cleaned up.
- `TestMain` runs everything; `--tests <filter>` selects by `Class.method` substring.

```java
package com.yarlis.applogger.tail;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

public class ExampleTest {
    @Test
    public void readsLastLine() throws Exception {
        var file = Temp.file(Temp.dir(), "a.log", "one\ntwo\n");
        Assert.eq(java.util.List.of("two"), TailReader.read(file, TailOptions.of(1)).lines());
    }
}
```

Tests must not need network access beyond loopback, and must pass on every OS. Service
code is tested with `FakeCommandRunner`, never against the real OS service manager;
the real thing is exercised by `ci/e2e-service.sh` and `ci/e2e-service.ps1` in CI.

## Common changes

### Add a configuration key

1. Describe it in `docs/SPEC.md` §3.
2. Parse and validate it in `config/ConfigParser.java` (and the record that holds it).
3. Document it in `src/dist/conf/applogger.conf.example` and keep
   `cli/ExampleConfig.java` identical (a test checks this).
4. Add it to the key table in `README.md` and to `docs/CONFIGURATION.md`.
5. Add a test, including the error message for an invalid value. A key that affects
   what is read or exposed also needs a line in the README "Security model" and
   `SECURITY.md`.

### Add an HTTP route

1. Describe it in `docs/SPEC.md` §6.
2. Add it to the router in `http/WebServer.java`, keeping the security checks in order
   (path check, Host check, proxy guard, method, auth). Never read the request body.
3. Document it in `docs/API.md` and the README route table.
4. Add a test in `http/WebServerTest.java`.

### Change the CLI, the config or the API

Update the agent skill in `skills/app-logger` in the same pull request: `SKILL.md`
for the commands an agent runs, `references/` for the detail. It is what AI coding
agents read, the build bundles it into the JAR, and tests check that every
`applogger <command>` it names exists. Keep `SKILL.md` short; detail goes into a
reference file that `SKILL.md` links to.

### Change an installer

- `install.sh` must stay POSIX `sh`: no arrays, no `local`, no `[[ ]]`, no `pipefail`.
  CI runs `shellcheck --shell=sh` on it. It must define only functions until its
  last line.
- `install.ps1` must work in Windows PowerShell 5.1 and PowerShell 7, stay plain
  ASCII, and keep everything inside its one script block.
- Never execute anything from the download before its checksum is verified, and
  never replace an existing install before the new one has run `version`.
- Keep `ci/e2e-install.sh` and `ci/e2e-install.ps1` green, and add a case there for
  every new option or refusal. Update `docs/SPEC.md` §12 and the README.

### Change the service layer

- Keep the system-scope safety rules: root-owned files on Linux and macOS
  (`PosixTrust`), location warnings on Windows (`WindowsTrust`), the system-scope config
  lookup, and helper programs by absolute path (`Programs`). Test them with
  `FakeFileFacts` and `FakeCommandRunner`.
- Keep the renderers (`SystemdUnit`, `LaunchdPlist`, `WindowsTaskXml`,
  `WindowsServiceScript`) pure, so their golden tests run on every OS.
- Run every external command through `CommandRunner`.
- Keep `ci/e2e-service.sh` and `ci/e2e-service.ps1` green on all six runners.
- Update `docs/SERVICES.md`.

## Branches, commits and pull requests

1. Fork the repository, or create a branch if you have write access. Never push to `main`.
2. Use Conventional Commits for messages:
   `feat:`, `fix:`, `docs:`, `build:`, `ci:`, `test:`, `refactor:`. Example:
   `fix: keep reading when a UTF-16 file starts with a BOM`.
3. Keep a pull request focused on one change. Include tests and doc updates.
4. Run `java build/Build.java` locally before pushing.
5. Open the pull request. Describe what changed, why, and how you tested it, including
   which operating systems you ran it on.

## CI expectations

Every pull request runs the `CI` workflow:

- **build** on Linux x64 and arm64, macOS arm64 and x64, Windows x64 and arm64: build,
  unit tests, distribution, smoke test and real service install/uninstall tests;
- **compat**: the test suite on Java 17 and 21 on Linux, macOS and Windows;
- **docker**: the container image against a mounted log;
- **ci-ok**: passes only when all of the above pass. It is the required check.

If a job fails only on one OS, the uploaded `diagnostics-*` artifact contains the
application output. Fix the cause rather than skipping the test; use `Assume` only for
tests that genuinely cannot apply on that OS.

## Releases

The version lives in the `VERSION` file (and in `.claude-plugin/plugin.json`, kept equal
by a test). Maintainers cut a release by pushing a tag
`vX.Y.Z` that matches it; the `Release` workflow builds and publishes everything. Add
your change to the `Unreleased` section of [CHANGELOG.md](CHANGELOG.md).

## Code of conduct and security

Please follow the [Code of Conduct](CODE_OF_CONDUCT.md). Report security problems
privately as described in [SECURITY.md](SECURITY.md), not in a public issue.

By contributing, you agree that your contribution is licensed under the
[Apache License 2.0](LICENSE).
