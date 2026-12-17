/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** {@code applogger upgrade}: version lookup, the decision what to do, the installer call. */
public class UpgradeCommandTest {

    private static final String SUMS = String.join("\n",
            "aaaa  applogger-0.3.0-linux-x64.tar.gz",
            "bbbb *applogger-0.3.0-windows-x64.zip",
            "cccc  applogger-0.3.0.jar",
            "dddd  something-else-9.9.9.jar",
            "");

    /** A machine that never touches the network or starts a process. */
    static final class Fake extends UpgradeCommand.Machine {
        final Map<String, String> env = new HashMap<>();
        String sums = SUMS;
        IOException fetchFailure;
        String fetchedFrom;
        List<String> installerArgs;
        int installerExit;

        Fake(Platform.OS os, String installed, Path appHome, Path appJar) {
            this.os = os;
            this.installedVersion = installed;
            this.appHome = appHome;
            this.appJar = appJar;
            this.runsFromJar = appJar != null;
            this.userHome = Temp.dir();
        }

        @Override
        String env(String name) {
            return env.get(name);
        }

        @Override
        String fetchLatestSums(String baseUrl) throws IOException {
            fetchedFrom = baseUrl;
            if (fetchFailure != null) {
                throw fetchFailure;
            }
            return sums;
        }

        @Override
        int runInstaller(List<String> arguments, PrintStream out) {
            installerArgs = new ArrayList<>(arguments);
            out.println("installer ran");
            return installerExit;
        }
    }

    record Run(int code, String out, String err) {
    }

    private static Run run(Fake machine, String... args) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = UpgradeCommand.run(List.of(args), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), machine);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    /** A directory laid out like an unpacked release archive. */
    private static Path archiveHome() {
        Path home = Temp.dir().resolve("App Logger");
        Temp.file(home, "lib/applogger.jar", "jar");
        Temp.file(home, "bin/applogger", "#!/bin/sh\n");
        return home;
    }

    private static Fake unixArchive(String installed) {
        Path home = archiveHome();
        return new Fake(Platform.OS.LINUX, installed, home, home.resolve("lib").resolve("applogger.jar"));
    }

    @Test
    public void findsTheNewestVersionInSha256Sums() {
        Assert.eq("0.3.0", UpgradeCommand.latestVersion(SUMS));
        Assert.eq("1.2.3-rc1", UpgradeCommand.latestVersion("x  applogger-1.2.3-rc1-macos-arm64.tar.gz\n"));
        Assert.eq("0.10.0", UpgradeCommand.latestVersion("x applogger-0.9.0.jar\ny applogger-0.10.0.jar\n"));
        Assert.eq(null, UpgradeCommand.latestVersion("<html>not found</html>\n"));
        Assert.eq(null, UpgradeCommand.latestVersion("x applogger-../../etc.jar\n"));
    }

    @Test
    public void ordersVersions() {
        Assert.isTrue(UpgradeCommand.compare("0.2.0", "0.1.9") > 0, "minor");
        Assert.isTrue(UpgradeCommand.compare("0.10.0", "0.9.0") > 0, "numbers, not text");
        Assert.isTrue(UpgradeCommand.compare("1.0.0", "1.0.0-rc1") > 0, "a release is newer than its candidates");
        Assert.isTrue(UpgradeCommand.compare("1.0.0-rc2", "1.0.0-rc1") > 0, "suffix");
        Assert.eq(0, UpgradeCommand.compare("0.1.1", "0.1.1"));
        Assert.isTrue(UpgradeCommand.compare("0.1.0", "0.0.0-dev") > 0, "a development build is older");
        Assert.isTrue(UpgradeCommand.compare("0.1.0", "garbage") > 0, "unreadable sorts first");
    }

    @Test
    public void upToDateChangesNothing() throws Exception {
        Fake same = unixArchive("0.3.0");
        Run r = run(same);
        Assert.eq(0, r.code(), r.err());
        Assert.contains(r.out(), "App Logger 0.3.0 is up to date.");
        Assert.eq(null, same.installerArgs);
        Assert.eq(UpgradeCommand.DEFAULT_BASE_URL, same.fetchedFrom);

        Fake newer = unixArchive("0.4.0");
        Run n = run(newer);
        Assert.eq(0, n.code(), n.err());
        Assert.contains(n.out(), "App Logger 0.4.0 is up to date (the latest release is 0.3.0).");
        Assert.eq(null, newer.installerArgs);
    }

    @Test
    public void checkOnlyReports() throws Exception {
        Fake machine = unixArchive("0.1.1");
        Run r = run(machine, "--check");
        Assert.eq(0, r.code(), r.err());
        Assert.contains(r.out(), "App Logger 0.3.0 is available (installed: 0.1.1).");
        Assert.contains(r.out(), "applogger upgrade");
        Assert.eq(null, machine.installerArgs);

        Run mirror = run(machine, "--check", "--base-url", "https://mirror.example/releases/");
        Assert.eq(0, mirror.code(), mirror.err());
        Assert.contains(mirror.out(), "applogger upgrade --base-url https://mirror.example/releases");

        Run pinned = run(machine, "--check", "--version", "0.2.0", "--base-url", "/tmp/my mirror");
        Assert.eq(0, pinned.code(), pinned.err());
        Assert.contains(pinned.out(), "applogger upgrade --version 0.2.0 --base-url '/tmp/my mirror'");
    }

    @Test
    public void unixArchiveRunsTheBundledInstaller() throws Exception {
        Fake machine = unixArchive("0.1.1");
        Temp.file(machine.appHome, "conf/applogger.conf", "[server]\n");
        Run r = run(machine);
        Assert.eq(0, r.code(), r.err());
        Assert.eq(List.of("--dir", machine.appHome.toString(), "--version", "0.3.0", "--no-path-update", "--quiet",
                "--no-bin-link"), machine.installerArgs);
        Assert.contains(r.out(), "Upgrading App Logger 0.1.1 to 0.3.0 in " + machine.appHome);
        Assert.contains(r.out(), "installer ran");
        Assert.contains(r.out(), "App Logger 0.3.0 is installed. Your conf/applogger.conf was kept.");
        Assert.contains(r.out(), "applogger restart");
    }

    @Test
    public void versionAndMirrorArePassedOn() throws Exception {
        Fake machine = unixArchive("0.3.0");
        machine.env.put("APPLOGGER_BASE_URL", "https://mirror.example/releases/");
        Run r = run(machine, "--version", "v0.2.0");
        Assert.eq(0, r.code(), r.err());
        Assert.eq(null, machine.fetchedFrom);   // a named version needs no lookup
        Assert.eq(List.of("--dir", machine.appHome.toString(), "--version", "0.2.0", "--no-path-update", "--quiet",
                "--no-bin-link", "--base-url", "https://mirror.example/releases"), machine.installerArgs);

        Fake same = unixArchive("0.3.0");
        Run s = run(same, "--version=0.3.0");
        Assert.eq(0, s.code());
        Assert.contains(s.out(), "already installed");
        Assert.eq(null, same.installerArgs);
    }

    @Test
    public void existingCommandLinkIsKept() throws Exception {
        Assume.that(!Platform.isWindows(), "symbolic links to a launcher");
        Fake machine = unixArchive("0.1.1");
        Path bin = Temp.dir().resolve("my bin");
        Files.createDirectories(bin);
        Files.createSymbolicLink(bin.resolve("applogger"), machine.appHome.resolve("bin").resolve("applogger"));
        Path other = Temp.dir();
        Files.createSymbolicLink(other.resolve("applogger"), Temp.file(other, "elsewhere", "x"));
        machine.env.put("PATH", other + java.io.File.pathSeparator + bin);
        Run r = run(machine);
        Assert.eq(0, r.code(), r.err());
        int i = machine.installerArgs.indexOf("--bin-dir");
        Assert.isTrue(i >= 0, machine.installerArgs.toString());
        Assert.eq(bin.toString(), machine.installerArgs.get(i + 1));
        Assert.isTrue(!machine.installerArgs.contains("--no-bin-link"), machine.installerArgs.toString());

        Path rel = Path.of("").toAbsolutePath().relativize(bin);
        machine.env.put("PATH", rel.toString());
        Assert.eq(bin.normalize(), UpgradeCommand.commandLinkDir(machine));
    }

    @Test
    public void installerFailureIsReported() throws Exception {
        Fake machine = unixArchive("0.1.1");
        machine.installerExit = 1;
        Run r = run(machine);
        Assert.eq(1, r.code());
        Assert.contains(r.err(), "the upgrade failed");
        Assert.contains(r.err(), "App Logger 0.1.1 is still installed");
    }

    @Test
    public void windowsGetsTheSteps() throws Exception {
        Path home = archiveHome();
        Fake machine = new Fake(Platform.OS.WINDOWS, "0.1.1", home, home.resolve("lib").resolve("applogger.jar"));
        Run r = run(machine);
        Assert.eq(1, r.code());
        Assert.eq(null, machine.installerArgs);
        Assert.contains(r.out(), "App Logger 0.3.0 is available (installed: 0.1.1).");
        Assert.contains(r.out(), "applogger stop");
        Assert.contains(r.out(), "install.ps1))) -InstallDir '" + home + "' -Version 0.3.0");
        Assert.contains(r.out(), "applogger start");
        Assert.eq(0, run(machine, "--check").code());
    }

    @Test
    public void plainJarGetsTheSteps() throws Exception {
        Path jar = Temp.file(Temp.dir(), "applogger.jar", "jar");
        Fake machine = new Fake(Platform.OS.LINUX, "0.1.1", null, jar);
        Run r = run(machine);
        Assert.eq(1, r.code());
        Assert.contains(r.out(), UpgradeCommand.DEFAULT_BASE_URL + "/download/v0.3.0/applogger-0.3.0.jar");
        Assert.contains(r.out(), jar.toString());
        Assert.contains(r.out(), "curl -fsSL");

        Fake classes = new Fake(Platform.OS.LINUX, "0.0.0-dev", null, null);
        Run c = run(classes);
        Assert.eq(1, c.code());
        Assert.contains(c.out(), "java build/Build.java");
    }

    @Test
    public void lookupFailureSuggestsTheInstaller() throws Exception {
        Fake machine = unixArchive("0.1.1");
        machine.fetchFailure = new IOException("HTTP 503");
        Run r = run(machine);
        Assert.eq(1, r.code());
        Assert.contains(r.err(), "could not find the latest release");
        Assert.contains(r.err(), "HTTP 503");
        Assert.contains(r.err(), "install.sh | sh -s -- --dir ");
        Assert.eq(null, machine.installerArgs);

        machine.fetchFailure = null;
        machine.sums = "nothing useful\n";
        Assert.eq(1, run(machine).code());
    }

    @Test
    public void usageErrors() {
        String[][] cases = {
                {"--version", "latest"},
                {"--version", "1.0"},
                {"--bogus"},
                {"extra"},
                {"--base-url", "http://insecure.example/releases"},
                {"--check=yes"},
        };
        for (String[] args : cases) {
            Assert.throwsType(UsageException.class, () -> run(unixArchive("0.1.1"), args));
        }
    }

    @Test
    public void readsSumsFromALocalMirror() throws Exception {
        Path mirror = Temp.dir().resolve("my mirror");
        Temp.file(mirror, "latest/download/SHA256SUMS", SUMS);
        String fileUri = mirror.toUri().toString();
        if (fileUri.endsWith("/")) {
            fileUri = fileUri.substring(0, fileUri.length() - 1);
        }
        Assert.eq(SUMS, UpgradeCommand.fetch(mirror.toString(), "latest/download/SHA256SUMS", "0.1.1"));
        Assert.eq(SUMS, UpgradeCommand.fetch(fileUri, "latest/download/SHA256SUMS", "0.1.1"));
        String localhostUri = fileUri.replaceFirst("^file://", "file://localhost");
        Assert.eq(SUMS, UpgradeCommand.fetch(localhostUri, "latest/download/SHA256SUMS", "0.1.1"));
        Assert.throwsType(IOException.class, () -> UpgradeCommand.fetch(mirror.toString(), "nope", "0.1.1"));
        Assert.throwsType(IOException.class, () -> UpgradeCommand.fetch("file://bad host/mirror", "latest/download/SHA256SUMS", "0.1.1"));
        Assert.throwsType(IOException.class, () -> UpgradeCommand.fetch("file://localhost", "latest/download/SHA256SUMS", "0.1.1"));
    }

    @Test
    public void installerIsBundledAndMatchesTheRepository() throws Exception {
        try (InputStream in = UpgradeCommand.class.getResourceAsStream(UpgradeCommand.INSTALLER_RESOURCE)) {
            Assert.isTrue(in != null, "install.sh is bundled");
            String bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Assert.isTrue(bundled.startsWith("#!/bin/sh"), "a POSIX sh script");
            for (String option : new String[] {"--dir", "--version", "--bin-dir", "--base-url", "--no-path-update",
                    "--no-bin-link", "--quiet"}) {
                Assert.contains(bundled, option);
            }
        }
    }

    @Test
    public void helpAndAlias() {
        MainTest.Run help = MainTest.run("help", "upgrade");
        Assert.eq(0, help.code());
        Assert.contains(help.out(), "Usage: applogger upgrade");
        Assert.eq(help.out(), MainTest.run("update", "--help").out());
        Assert.contains(MainTest.run("help").out(), "  upgrade");
        Assert.eq(2, MainTest.run("upgrade", "--bogus").code());
        Assert.eq(2, MainTest.run("update", "--version", "nope").code());
    }
}
