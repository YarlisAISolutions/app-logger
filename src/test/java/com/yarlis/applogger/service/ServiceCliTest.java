/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/** Names, argument parsing, usage errors, OS-independent behaviour. */
public class ServiceCliTest {

    @Test
    public void validatesNames() {
        for (String ok : List.of("applogger", "e2e", "a", "A.b_c-d", "x234567890123456789012345678901z")) {
            Assert.isTrue(ServiceNames.isValid(ok), ok);
        }
        for (String bad : List.of("", "-x", ".x", "a b", "a/b", "a\\b", "\u00E9", "x2345678901234567890123456789012z")) {
            Assert.isFalse(ServiceNames.isValid(bad), bad);
        }
        Assert.isFalse(ServiceNames.isValid(null), "null");
        ServiceException e = Assert.throwsType(ServiceException.class, () -> ServiceNames.validate("a b"));
        Assert.eq(2, e.exitCode());
    }

    @Test
    public void derivedNames() {
        Assert.eq("applogger.service", ServiceNames.systemdUnit("applogger"));
        Assert.eq("e2e.service", ServiceNames.systemdUnit("e2e"));
        Assert.eq("com.yarlis.applogger", ServiceNames.launchdLabel("applogger"));
        Assert.eq("com.yarlis.applogger.e2e", ServiceNames.launchdLabel("e2e"));
        Assert.eq("AppLogger", ServiceNames.windowsService("applogger"));
        Assert.eq("AppLogger-e2e", ServiceNames.windowsService("e2e"));
        Assert.eq("\\AppLogger\\applogger", ServiceNames.task("applogger"));
        Assert.eq("\\AppLogger\\e2e", ServiceNames.task("e2e"));
        Assert.eq("App Logger", ServiceNames.windowsDisplayName("applogger"));
        Assert.eq("App Logger (e2e)", ServiceNames.windowsDisplayName("e2e"));
    }

    @Test
    public void parsesBothOptionStyles() throws Exception {
        ServiceCli.Options a = ServiceCli.parse("install",
                List.of("--scope", "system", "--name=e2e", "--config", "x.conf", "--mode=task", "--dry-run"));
        Assert.eq(Scope.SYSTEM, a.scope);
        Assert.eq("e2e", a.name);
        Assert.eq("x.conf", a.config);
        Assert.eq(ServiceManagers.Mode.TASK, a.mode);
        Assert.isTrue(a.modeGiven, "mode given");
        Assert.isTrue(a.dryRun, "dry run");
        ServiceCli.Options d = ServiceCli.parse("status", List.of());
        Assert.eq(Scope.USER, d.scope);
        Assert.eq("applogger", d.name);
        Assert.eq(ServiceManagers.Mode.AUTO, d.mode);
        Assert.isFalse(d.modeGiven, "mode not given");
        Assert.eq(Scope.SYSTEM, ServiceCli.parse("status", List.of("--scope=SYSTEM")).scope);
    }

    @Test
    public void usageErrors() {
        String[][] cases = {
                {"install", "--scope", "everyone"},
                {"install", "--scope"},
                {"install", "--scope="},
                {"install", "--name", "bad name"},
                {"install", "--mode", "service"},
                {"install", "--bogus"},
                {"install", "extra"},
                {"status", "--dry-run"},
                {"install", "--dry-run=yes"},
                {"install", "--name", "a", "--name", "b"},
                {"install", "--log-file", "x"},
                {"frobnicate"},
                {},
        };
        for (String[] args : cases) {
            Fixture f = new Fixture(Platform.OS.LINUX);
            int code = f.run(args);
            Assert.eq(2, code, String.join(" ", args) + "\n" + f.all());
            Assert.isFalse(f.err().isBlank(), "message for " + String.join(" ", args));
            Assert.eq(List.of(), f.commands(), "no commands for " + String.join(" ", args));
        }
    }

    @Test
    public void helpPrintsUsage() {
        for (String[] args : new String[][]{{"help"}, {"--help"}, {"install", "--help"}, {"status", "-h"}}) {
            Fixture f = new Fixture(Platform.OS.LINUX);
            Assert.eq(0, f.run(args));
            Assert.contains(f.out(), "Usage: applogger service <command>");
            Assert.contains(f.out(), "--mode auto|native|task");
        }
    }

    @Test
    public void missingConfigIsAConfigError() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(2, f.run("install", "--config", "nope.conf"));
        Assert.contains(f.err(), "Config file not found: " + f.work.resolve("nope.conf"));
        Assert.contains(f.err(), "applogger init");
    }

    @Test
    public void configLookupOrder() throws Exception {
        Fixture f = new Fixture(Platform.OS.LINUX);
        // ./applogger.conf exists in the working directory
        Assert.eq(f.config, ConfigLookup.find(f.ctx, null));
        // APPLOGGER_CONFIG wins over ./applogger.conf
        Path other = Temp.file(Temp.dir(), "other.conf", "");
        f.env.put("APPLOGGER_CONFIG", other.toString());
        Assert.eq(other, ConfigLookup.find(f.ctx, null));
        // a relative --config is resolved against the working directory
        Assert.eq(f.config, ConfigLookup.find(f.ctx, "applogger.conf"));
        Assert.isTrue(ConfigLookup.find(f.ctx, "applogger.conf").isAbsolute(), "absolute");
        // user config dir, then system config dir
        Fixture g = new Fixture(Platform.OS.LINUX);
        g.ctx.cwd = Temp.dir();
        Assert.isNull(ConfigLookup.find(g.ctx, null), "nothing yet");
        Path system = g.real(Path.of("/etc/applogger/applogger.conf"));
        Temp.file(system.getParent(), "applogger.conf", "");
        Assert.eq(Path.of("/etc/applogger/applogger.conf"), ConfigLookup.find(g.ctx, null));
        Path user = Temp.file(g.home.resolve(".config").resolve("applogger"), "applogger.conf", "");
        Assert.eq(user, ConfigLookup.find(g.ctx, null));
        ServiceException e = Assert.throwsType(ServiceException.class,
                () -> ConfigLookup.require(new Fixture(Platform.OS.LINUX).withCwd(Temp.dir()).ctx, null));
        Assert.contains(e.getMessage(), "No config file found");
    }

    @Test
    public void serverUrlFromConfig() {
        Path dir = Temp.dir();
        Assert.eq("http://127.0.0.1:18765", ConfigLookup.serverUrl(
                Temp.file(dir, "a.conf", "\uFEFF# c\n[server]\nhost = 127.0.0.1\nport = 18765\n[source:x]\nport = 1\n")));
        Assert.eq("http://127.0.0.1:9000", ConfigLookup.serverUrl(Temp.file(dir, "b.conf", "[SERVER]\nhost=0.0.0.0\nport=9000\n")));
        Assert.eq("http://[::1]:8765", ConfigLookup.serverUrl(Temp.file(dir, "c.conf", "[server]\nhost = ::1\n")));
        Assert.eq("http://127.0.0.1:8765", ConfigLookup.serverUrl(null));
    }

    @Test
    public void refusesToInstallFromClassesDirectory() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.ctx.runsFromJar = false;
        f.ctx.appJar = Path.of("/src/app-logger/out/classes");
        Assert.eq(1, f.run("install", "--config", f.config.toString()));
        Assert.contains(f.err(), "not from a JAR file");
        Assert.contains(f.err(), "release archive");
        Assert.eq(List.of(), f.commands());
    }

    @Test
    public void unsupportedOperatingSystem() {
        Fixture f = new Fixture(Platform.OS.OTHER);
        Assert.eq(1, f.run("install"));
        Assert.contains(f.err(), "supports systemd (Linux), launchd (macOS) and Windows");
        Assert.contains(f.err(), "nohup ");
        Assert.eq(List.of(), f.commands());

        Fixture p = new Fixture(Platform.OS.OTHER);
        Assert.eq(0, p.run("print"));
        Assert.contains(p.out(), "nohup '/opt/app logger/runtime/bin/java'");
        Assert.contains(p.out(), "--log-file");

        Fixture s = new Fixture(Platform.OS.OTHER);
        Assert.eq(1, s.run("status"));
        Assert.contains(s.err(), "applogger service print");
    }

    @Test
    public void modeIsIgnoredOutsideWindows() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("print", "--mode", "native"));
        Assert.contains(f.err(), "--mode applies to Windows only");
        Assert.contains(f.out(), "[Service]");
    }

    @Test
    public void runNativeRefusesWhenUnsupported() {
        // On Windows with Java 22+ the native host exists; "unsupported" can only be tested elsewhere.
        if (!com.yarlis.applogger.service.windows.NativeServiceHost.isSupported()) {
            Fixture f = new Fixture(Platform.OS.WINDOWS);
            Assert.eq(1, f.run("run-native", "--name", "AppLogger-e2e", "--config", f.config.toString()));
            Assert.contains(f.err(), "Java 22");
        }
        Assert.eq(2, new Fixture(Platform.OS.WINDOWS).run("run-native", "--scope", "system"));
    }

    @Test
    public void publicEntryPointNeverThrows() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = ServiceCli.run(List.of("bogus"), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        Assert.eq(2, code);
        Assert.contains(err.toString(StandardCharsets.UTF_8), "unknown service command 'bogus'");
    }
}
