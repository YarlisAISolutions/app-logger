/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigParser;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class SetupWizardTest {

    private final Path dir = Temp.dir();

    private static String answers(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    @Test
    public void saveOnlyWritesAValidConfig() throws Exception {
        Path log = Temp.file(dir, "app.log", "x\n");
        Path target = dir.resolve("conf").resolve("applogger.conf");
        MainTest.Run r = MainTest.runWithInput(answers(
                log.toString(),     // path
                "",                 // name: default (derived "app")
                "abc",              // lines: invalid
                "50",               // lines
                "1s",               // interval
                "y",                // add another
                dir + "/logs/*.log",// glob, nothing matches yet
                "app",              // name already taken
                "web",              // name
                "",                 // lines default
                "",                 // interval default
                "n",                // no more
                "9090",             // port
                "",                 // bind: this machine
                "",                 // save path: default (--config)
                "4"),               // save only
                "setup", "--config", target.toString());
        Assert.eq(0, r.code(), r.out() + r.err());
        Assert.contains(r.out(), "Saved " + target);
        Assert.contains(r.out(), "applogger run --config \"" + target + "\"");
        Assert.contains(r.out(), "'abc' is not a whole number");
        Assert.contains(r.out(), "That name is already used.");
        Assert.contains(r.out(), "nothing matches this path yet");
        Config c = ConfigParser.load(target);
        Assert.eq("127.0.0.1", c.server().host());
        Assert.eq(9090, c.server().port());
        Assert.isNull(c.server().token(), "no token for loopback");
        Assert.eq(2, c.sources().size());
        SourceConfig app = c.sources().get(0);
        Assert.eq("app", app.name());
        Assert.eq(log.toString(), app.path());
        Assert.eq(50, app.lines());
        Assert.eq(Duration.ofSeconds(1), app.interval());
        SourceConfig web = c.sources().get(1);
        Assert.eq("web", web.name());
        Assert.eq(dir + "/logs/*.log", web.path());
        Assert.eq(200, web.lines());
        Assert.eq(Duration.ofMinutes(2), web.interval());
    }

    @Test
    public void allInterfacesGeneratesAToken() throws Exception {
        Path target = dir.resolve("applogger.conf");
        MainTest.Run r = MainTest.runWithInput(answers(
                "C:\\Program Files\\My App\\logs\\cost$5.log", "winapp", "", "", "n",
                "", "2", "", "4"), "setup", "--config", target.toString());
        Assert.eq(0, r.code(), r.out() + r.err());
        Config c = ConfigParser.load(target);
        Assert.eq("0.0.0.0", c.server().host());
        String token = c.server().token();
        Assert.notNull(token, "token");
        Assert.eq(32, token.length());
        Assert.isTrue(token.matches("[A-Za-z0-9]{32}"), token);
        Assert.contains(r.out(), token);
        Assert.eq("C:\\Program Files\\My App\\logs\\cost$5.log", c.sources().get(0).path(),
                "Windows path and $ survive the round trip");
        Assert.contains(Files.readString(target), "cost$$5.log");
    }

    @Test
    public void refusesToOverwriteUnlessConfirmed() throws Exception {
        Path log = Temp.file(dir, "app.log", "x\n");
        Path existing = Temp.file(dir, "applogger.conf", "keep me");
        Path other = dir.resolve("other.conf");
        MainTest.Run r = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "", "",
                existing.toString(), "n",            // do not overwrite
                other.toString(), "4"), "setup", "--config", existing.toString());
        Assert.eq(0, r.code(), r.out() + r.err());
        Assert.eq("keep me", Files.readString(existing));
        Assert.isTrue(Files.exists(other), "saved elsewhere");
    }

    @Test
    public void endOfInputCancelsWithoutWriting() throws Exception {
        Path target = dir.resolve("applogger.conf");
        MainTest.Run r = MainTest.runWithInput(answers(dir.resolve("a.log").toString(), "a"), "setup", "--config",
                target.toString());
        Assert.eq(1, r.code());
        Assert.contains(r.err(), "setup cancelled");
        Assert.isFalse(Files.exists(target), "nothing written");
        Assert.eq(1, MainTest.runWithInput("", "setup", "--config", target.toString()).code());
    }

    @Test
    public void serviceModesCallServiceCliAndExplainHowToRetry() throws Exception {
        Path log = Temp.file(dir, "app.log", "x\n");
        Path target = dir.resolve("svc.conf");
        List<List<String>> calls = new ArrayList<>();
        AtomicInteger result = new AtomicInteger(1);
        SetupWizard.ServiceInstaller before = SetupWizard.serviceInstaller;
        java.util.function.BooleanSupplier wasElevated = SetupWizard.elevated;
        SetupWizard.elevated = () -> true;   // root / elevated: the wizard installs directly
        SetupWizard.serviceInstaller = (args, out, err) -> {
            calls.add(args);
            return result.get();
        };
        try {
            MainTest.Run failed = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "", "", "", "2", ""),
                    "setup", "--config", target.toString());
            Assert.eq(1, failed.code());
            Assert.contains(failed.out(), "When should the service run?");
            Assert.eq(List.of("install", "--scope", "user", "--config", target.toString(), "--start", "always"),
                    calls.get(0));
            Assert.contains(failed.err(), "applogger service install --scope user --config \"" + target + "\"" + System.lineSeparator());
            Assert.isTrue(Files.exists(target), "config saved even though the install failed");

            result.set(0);
            MainTest.Run ok = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "", "", "", "y", "3", "2"),
                    "setup", "--config", target.toString());
            Assert.eq(0, ok.code(), ok.err());
            Assert.eq("system", calls.get(1).get(2));
            Assert.eq(List.of("--start", "on-demand"), calls.get(1).subList(5, 7));
            Assert.contains(ok.out(), "Installed.");

            // On a schedule: a bad window is asked again; the defaults are 08:00-18:00 on weekdays.
            MainTest.Run scheduled = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "", "", "", "y",
                    "2", "3", "9-17", "", "22:00-06:00", "sat,sun"), "setup", "--config", target.toString());
            Assert.eq(0, scheduled.code(), scheduled.err());
            Assert.contains(scheduled.out(), "Invalid run window '9-17'");
            Assert.eq(List.of("--start", "scheduled", "--window", "22:00-06:00", "--days", "sat,sun"),
                    calls.get(2).subList(5, 11));
        } finally {
            SetupWizard.serviceInstaller = before;
            SetupWizard.elevated = wasElevated;
        }
    }

    @Test
    public void systemServiceWithoutRootPrintsTheStepsInsteadOfInstalling() throws Exception {
        Path log = Temp.file(dir, "app.log", "x\n");
        Path target = dir.resolve("mine.conf");
        List<List<String>> calls = new ArrayList<>();
        SetupWizard.ServiceInstaller before = SetupWizard.serviceInstaller;
        java.util.function.BooleanSupplier wasElevated = SetupWizard.elevated;
        SetupWizard.elevated = () -> false;
        SetupWizard.serviceInstaller = (args, out, err) -> {
            calls.add(args);
            return 0;
        };
        try {
            MainTest.Run r = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "", "", "", "3"),
                    "setup", "--config", target.toString());
            Assert.eq(0, r.code(), r.err());
            Assert.eq(List.of(), calls, "ServiceCli is not called without root");
            Assert.isTrue(Files.exists(target), "the configuration is saved");
            Path systemDir = com.yarlis.applogger.util.Platform.dirs().systemConfig();
            for (String command : SetupWizard.systemInstallCommands(target, com.yarlis.applogger.util.Platform.os(),
                    systemDir, SetupWizard.launcher())) {
                Assert.contains(r.out(), command);
            }
        } finally {
            SetupWizard.serviceInstaller = before;
            SetupWizard.elevated = wasElevated;
        }
    }

    @Test
    public void elevatedWizardDefaultsToTheSystemConfigDirectory() throws Exception {
        Path log = Temp.file(dir, "app.log", "x\n");
        Path target = dir.resolve("chosen.conf");
        java.util.function.BooleanSupplier wasElevated = SetupWizard.elevated;
        try {
            SetupWizard.elevated = () -> true;
            MainTest.Run admin = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "", "",
                    target.toString(), "4"), "setup");
            Assert.eq(0, admin.code(), admin.err());
            Path systemFile = com.yarlis.applogger.util.Platform.dirs().systemConfig().resolve("applogger.conf");
            Assert.contains(admin.out(), "Save the configuration to [" + systemFile + "]");

            SetupWizard.elevated = () -> false;
            MainTest.Run user = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "", "",
                    target.toString(), "y", "4"), "setup");
            Assert.eq(0, user.code(), user.err());
            Path userFile = com.yarlis.applogger.util.Platform.dirs().userConfig().resolve("applogger.conf");
            Assert.contains(user.out(), "Save the configuration to [" + userFile + "]");
        } finally {
            SetupWizard.elevated = wasElevated;
        }
    }

    @Test
    public void systemInstallCommandsPerOs() {
        Path saved = Path.of("/home/siri/.config/applogger/applogger.conf");
        List<String> posix = SetupWizard.systemInstallCommands(saved, com.yarlis.applogger.util.Platform.OS.LINUX,
                Path.of("/etc/applogger"), "\"/opt/applogger/bin/applogger\"");
        Assert.eq(List.of(
                "sudo mkdir -p \"" + Path.of("/etc/applogger") + "\" && sudo install -m 600 -o root \"" + saved + "\" \""
                        + Path.of("/etc/applogger").resolve("applogger.conf") + "\"",
                "sudo \"/opt/applogger/bin/applogger\" service install --scope system --config \""
                        + Path.of("/etc/applogger").resolve("applogger.conf") + "\""), posix);
        Path programData = Path.of("ProgramData", "AppLogger");
        List<String> windows = SetupWizard.systemInstallCommands(saved, com.yarlis.applogger.util.Platform.OS.WINDOWS,
                programData, "applogger");
        Assert.contains(windows.get(0), "Run as administrator");
        Assert.eq("copy \"" + saved + "\" \"" + programData.resolve("applogger.conf") + "\"", windows.get(2));
        Assert.eq("applogger service install --scope system --config \"" + programData.resolve("applogger.conf")
                + "\"", windows.get(3));
        Assert.isFalse(String.join(" ", windows).contains("sudo"), "no sudo on Windows");
    }

    @Test
    public void runNowStartsInTheForeground() throws Exception {
        Path log = Temp.file(dir, "app.log", "x\n");
        Path target = dir.resolve("run.conf");
        int free;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())) {
            free = probe.getLocalPort();
        }
        AtomicInteger port = new AtomicInteger();
        RunCommand.onStarted = app -> {
            port.set(app.port());
            app.close();
        };
        try {
            MainTest.Run r = MainTest.runWithInput(answers(log.toString(), "", "", "", "n", "0", String.valueOf(free), "", "",
                    "1"), "setup", "--config", target.toString());
            Assert.eq(0, r.code(), r.out() + r.err());
            Assert.contains(r.out(), "Starting. Dashboard: http://127.0.0.1:" + free + "/");
        } finally {
            RunCommand.onStarted = null;
        }
        Assert.eq(free, port.get());
    }

    @Test
    public void relativeAnswersBecomeAbsolute() {
        String sep = dir.getFileSystem().getSeparator();
        Assert.eq(dir.resolve("logs").resolve("app.log").toString(), SetupWizard.absolutize("logs/app.log", dir));
        Assert.eq(dir + sep + "logs/*.log", SetupWizard.absolutize("logs/*.log", dir));
        Assert.eq("/var/log/x.log", SetupWizard.absolutize("/var/log/x.log", dir));
        Assert.eq("C:\\x.log", SetupWizard.absolutize("C:\\x.log", dir));
        Assert.eq("\\\\server\\share\\x.log", SetupWizard.absolutize("\\\\server\\share\\x.log", dir));
        Assert.eq("~/x.log", SetupWizard.absolutize("~/x.log", dir));
    }

    @Test
    public void tokensAreRandom() {
        String a = SetupWizard.newToken();
        String b = SetupWizard.newToken();
        Assert.eq(SetupWizard.TOKEN_LENGTH, a.length());
        Assert.isFalse(a.equals(b), "two tokens differ");
    }
}
