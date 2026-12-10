/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/** macOS / launchd command sequences against a fake runner. */
public class LaunchdServiceTest {

    private static final String LABEL = "com.yarlis.applogger";

    private static Fixture mac() {
        Fixture f = new Fixture(Platform.OS.MACOS);
        f.runner.on("id -u", 0, "501\n");
        f.runner.on("launchctl bootout", 3, "Boot-out failed: 3: No such process\n");
        f.runner.on("launchctl print", 113, "Could not find service \"x\" in domain for port\n");
        return f;
    }

    private static Path agent(Fixture f, String label) {
        return f.home.resolve("Library").resolve("LaunchAgents").resolve(label + ".plist");
    }

    @Test
    public void installUserAgent() throws Exception {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        Path plist = agent(f, LABEL);
        Assert.eq(List.of(
                "id -u",
                "launchctl bootout gui/501/" + LABEL,
                "launchctl bootout user/501/" + LABEL,
                "launchctl bootstrap gui/501 " + plist,
                "launchctl kickstart -k gui/501/" + LABEL), f.commands());
        String text = Files.readString(plist, StandardCharsets.UTF_8);
        Assert.contains(text, "<string>" + LABEL + "</string>");
        Path log = f.home.resolve("Library").resolve("Logs").resolve("AppLogger").resolve("applogger.log");
        Assert.contains(text, "<key>StandardOutPath</key>\n  <string>" + Text.xml(Text.unixPath(log)) + "</string>");
        Assert.isTrue(Files.isDirectory(log.getParent()), "log directory created");
        Assert.contains(f.out(), "launchd agent");
        Assert.contains(f.out(), "Logs:       tail -f ");
        if (Files.getFileStore(plist).supportsFileAttributeView("posix")) {
            Assert.eq("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(plist)));
        }
    }

    @Test
    public void fallsBackToUserDomainWithoutGuiSession() {
        Fixture f = mac();
        f.runner.on("launchctl bootstrap gui/", 125, "Bootstrap failed: 125: Domain does not support specified action\n");
        Assert.eq(0, f.run("install", "--name", "e2e", "--config", f.config.toString()), f.all());
        String label = LABEL + ".e2e";
        List<String> commands = f.commands();
        Assert.eq("launchctl bootstrap user/501 " + agent(f, label), commands.get(commands.size() - 2));
        Assert.eq("launchctl kickstart -k user/501/" + label, commands.get(commands.size() - 1));
    }

    @Test
    public void bootstrapFailureReportsBothDomains() {
        Fixture f = mac();
        f.runner.on("launchctl bootstrap gui/", 125, "Bootstrap failed: 125: gui says no\n");
        f.runner.on("launchctl bootstrap user/", 5, "Bootstrap failed: 5: Input/output error\n");
        Assert.eq(1, f.run("install", "--config", f.config.toString()));
        Assert.contains(f.err(), "into launchd failed (exit code 5)");
        Assert.contains(f.err(), "gui says no");
        Assert.contains(f.err(), "Input/output error");
        Assert.contains(f.err(), "plutil -lint");
    }

    @Test
    public void installSystemDaemonAsRoot() throws Exception {
        Fixture f = mac();
        f.runner.on("id -u", 0, "0\n");
        Assert.eq(0, f.run("install", "--scope", "system", "--config", f.config.toString()), f.all());
        Path plist = Path.of("/Library/LaunchDaemons/" + LABEL + ".plist");
        Assert.eq(List.of("id -u", "launchctl bootout system/" + LABEL, "launchctl bootstrap system " + plist,
                "launchctl kickstart -k system/" + LABEL), f.commands());
        Assert.isTrue(Files.isRegularFile(f.real(plist)), "plist written");
        Assert.isTrue(Files.isDirectory(f.real(Path.of("/Library/Logs/AppLogger"))), "log dir");
        Assert.contains(Files.readString(f.real(plist), StandardCharsets.UTF_8), "/Library/Logs/AppLogger/applogger.log");
    }

    @Test
    public void systemDaemonNeedsRoot() {
        Fixture f = mac();
        Assert.eq(1, f.run("install", "--scope", "system", "--config", f.config.toString()));
        Assert.contains(f.err(), "needs root privileges");
        Assert.contains(f.err(), "applogger.jar' service install --scope system --config ");
        Assert.eq(List.of("id -u"), f.commands());
    }

    @Test
    public void statusRunningStoppedNotInstalled() {
        Fixture f = mac();
        Assert.eq(4, f.run("status"), f.all());
        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        Assert.eq(3, f.run("status"), f.all());
        Assert.contains(f.out(), "stopped (not loaded)");
        f.runner.on("launchctl print gui/501/" + LABEL, 0, "gui/501/com.yarlis.applogger = {\n\tactive count = 1\n"
                + "\tstate = running\n\tpid = 4242\n}\n");
        Assert.eq(0, f.run("status"), f.all());
        Assert.contains(f.out(), "running (loaded in gui/501, state = running, pid 4242)");
        f.runner.on("launchctl print gui/501/" + LABEL, 0, "\tstate = not running\n");
        Assert.eq(3, f.run("status"));
    }

    @Test
    public void stopStartRestartUninstall() {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        f.runner.on("launchctl print gui/501/" + LABEL, 0, "\tstate = running\n");
        f.runner.on("launchctl bootout", 0, "");
        f.runner.calls.clear();
        Assert.eq(0, f.run("stop"), f.all());
        Assert.isTrue(f.commands().contains("launchctl bootout gui/501/" + LABEL), f.all());
        Assert.isTrue(Files.isRegularFile(agent(f, LABEL)), "plist kept on stop");

        f.runner.on("launchctl print gui/501/" + LABEL, 113, "not found\n");
        f.runner.calls.clear();
        Assert.eq(0, f.run("start"), f.all());
        List<String> commands = f.commands();
        Assert.eq("launchctl bootstrap gui/501 " + agent(f, LABEL), commands.get(commands.size() - 2));
        Assert.eq("launchctl kickstart gui/501/" + LABEL, commands.get(commands.size() - 1));

        f.runner.on("launchctl print gui/501/" + LABEL, 0, "\tstate = running\n");
        f.runner.calls.clear();
        Assert.eq(0, f.run("restart"), f.all());
        Assert.isTrue(f.commands().contains("launchctl kickstart -k gui/501/" + LABEL), f.all());

        f.runner.calls.clear();
        Assert.eq(0, f.run("uninstall"), f.all());
        Assert.isTrue(f.commands().contains("launchctl bootout gui/501/" + LABEL), f.all());
        Assert.isFalse(Files.exists(agent(f, LABEL)), "plist deleted");
    }

    @Test
    public void stopFailureWhileStillLoadedIsReported() {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        f.runner.on("launchctl print gui/501/" + LABEL, 0, "\tstate = running\n");
        f.runner.on("launchctl bootout gui/", 5, "Boot-out failed: 5: Input/output error\n");
        Assert.eq(1, f.run("stop"));
        Assert.contains(f.err(), "Stopping " + LABEL + " failed (exit code 5)");
        Assert.contains(f.err(), "Input/output error");
    }

    @Test
    public void controlWhenNotInstalled() {
        Fixture f = mac();
        Assert.eq(1, f.run("stop"));
        Assert.contains(f.err(), "is not installed");
        Assert.eq(0, f.run("uninstall"));
        Assert.contains(f.out(), "nothing to do");
    }

    @Test
    public void dryRunChangesNothing() {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--dry-run", "--config", f.config.toString()), f.all());
        Assert.eq(List.of(), f.runner.mutating("id -u"));
        Assert.isFalse(Files.exists(agent(f, LABEL)), "no plist");
        Assert.contains(f.out(), "<key>KeepAlive</key>");
        Assert.contains(f.out(), "would run: launchctl bootstrap gui/501 ");
        Assert.contains(f.out(), "would run: launchctl kickstart -k gui/501/" + LABEL);
    }

    @Test
    public void printShowsPlist() {
        Fixture f = mac();
        Assert.eq(0, f.run("print", "--name", "e2e", "--config", f.config.toString()));
        Assert.isTrue(f.out().startsWith("<?xml"), f.out());
        Assert.contains(f.out(), "<string>com.yarlis.applogger.e2e</string>");
        Assert.eq(List.of(), f.commands());
    }
}
