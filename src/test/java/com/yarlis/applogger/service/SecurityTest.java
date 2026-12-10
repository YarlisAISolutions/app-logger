/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** System-scope trust checks, --run-as, helper-program resolution and Windows hardening. */
public class SecurityTest {

    private static final Path JAVA = Path.of("/opt/applogger/runtime/bin/java");
    private static final Path JAR = Path.of("/opt/applogger/lib/applogger.jar");
    private static final Path CONFIG = Path.of("/etc/applogger/applogger.conf");

    // ------------------------------------------------------------------ PosixTrust (pure)

    @Test
    public void rootOwnedTreeIsTrusted() {
        PosixTrust.Result result = PosixTrust.check(new FakeFileFacts(), false, JAVA, JAR, CONFIG);
        Assert.isTrue(result.trusted(), String.valueOf(result.problems()));
        Assert.eq(JAVA, result.java());
        Assert.eq(JAR, result.jar());
        Assert.eq(CONFIG, result.config());
    }

    @Test
    public void userOwnedJarIsRefused() {
        FakeFileFacts facts = new FakeFileFacts().set(JAR, 1000, 1000, 0644);
        PosixTrust.Result result = PosixTrust.check(facts, false, JAVA, JAR, CONFIG);
        Assert.eq(1, result.problems().size());
        Assert.eq(JAR, result.problems().get(0).path());
        String report = PosixTrust.report(result, false, false);
        Assert.contains(report, "Refusing to install a system service");
        Assert.contains(report, JAR + " - is not owned by root (owner uid 1000, gid 1000, mode 0644 (rw-r--r--))");
        Assert.contains(report, "whoever can change these files can run code or read any file as root");
        Assert.contains(report, "sudo chown -R root:root <dir>; sudo chmod -R go-w <dir>");
        Assert.contains(report, "/opt");
        Assert.contains(report, "add --force");
        Assert.notContains(PosixTrust.report(result, false, true), "add --force");
        Assert.contains(PosixTrust.report(result, true, true), "WARNING:");
        Assert.contains(PosixTrust.report(result, true, true), "root:wheel");
    }

    @Test
    public void worldWritableParentIsRefused() {
        FakeFileFacts facts = new FakeFileFacts().set("/opt/applogger", 0, 0, 0777);
        PosixTrust.Result result = PosixTrust.check(facts, false, JAVA, JAR, CONFIG);
        Assert.eq(1, result.problems().size(), "listed once although two files are below it");
        Assert.eq(Path.of("/opt/applogger"), result.problems().get(0).path());
        Assert.eq("is writable by every user", result.problems().get(0).reason());
    }

    @Test
    public void stickyRootOwnedTmpIsAcceptedAsParent() {
        Path config = Path.of("/tmp/e2e/applogger.conf");
        FakeFileFacts facts = new FakeFileFacts().set("/tmp", 0, 0, 01777);
        Assert.isTrue(PosixTrust.check(facts, false, JAVA, JAR, config).trusted(), "sticky /tmp");
        facts.set("/tmp", 1000, 0, 01777);
        Assert.isFalse(PosixTrust.check(facts, false, JAVA, JAR, config).trusted(), "sticky but user-owned");
        facts.set("/tmp", 0, 0, 0777);
        Assert.isFalse(PosixTrust.check(facts, false, JAVA, JAR, config).trusted(), "world-writable, not sticky");
        facts.set("/tmp", 0, 0, 01777).set(config, 0, 0, 0666);
        Assert.isFalse(PosixTrust.check(facts, false, JAVA, JAR, config).trusted(), "file itself world-writable");
    }

    @Test
    public void groupWritableOnlyForRootOrMacAdmin() {
        FakeFileFacts facts = new FakeFileFacts().set("/opt/applogger/lib", 0, 0, 0775);
        Assert.isTrue(PosixTrust.check(facts, false, JAVA, JAR, CONFIG).trusted(), "gid 0");
        facts.set("/opt/applogger/lib", 0, 1000, 0775);
        PosixTrust.Result bad = PosixTrust.check(facts, false, JAVA, JAR, CONFIG);
        Assert.eq("is writable by group 1000", bad.problems().get(0).reason());
        facts.set("/opt/applogger/lib", 0, 80, 0775);
        Assert.isTrue(PosixTrust.check(facts, true, JAVA, JAR, CONFIG).trusted(), "macOS admin");
        Assert.isFalse(PosixTrust.check(facts, false, JAVA, JAR, CONFIG).trusted(), "gid 80 is not special on Linux");
        facts.set("/opt/applogger/lib", 0, 1000, 0755);
        Assert.isTrue(PosixTrust.check(facts, false, JAVA, JAR, CONFIG).trusted(), "other group, read-only");
    }

    @Test
    public void configInHomeDirectoryIsRefused() {
        Path config = Path.of("/home/siri/applogger.conf");
        FakeFileFacts facts = new FakeFileFacts().set("/home/siri", 1000, 1000, 0755).set(config, 1000, 1000, 0600);
        PosixTrust.Result result = PosixTrust.check(facts, false, JAVA, JAR, config);
        List<Path> paths = new ArrayList<>();
        result.problems().forEach(p -> paths.add(p.path()));
        Assert.eq(List.of(config, Path.of("/home/siri")), paths);
    }

    @Test
    public void symlinksAreResolvedAndTheTargetIsChecked() {
        FakeFileFacts facts = new FakeFileFacts().link("/opt/applogger", "/srv/applogger-1.0");
        PosixTrust.Result ok = PosixTrust.check(facts, false, JAVA, JAR, CONFIG);
        Assert.isTrue(ok.trusted(), String.valueOf(ok.problems()));
        Assert.eq(Path.of("/srv/applogger-1.0/lib/applogger.jar"), ok.jar());
        Assert.eq(Path.of("/srv/applogger-1.0/runtime/bin/java"), ok.java());
        facts.set("/srv/applogger-1.0", 1000, 1000, 0755);
        PosixTrust.Result bad = PosixTrust.check(facts, false, JAVA, JAR, CONFIG);
        Assert.eq(Path.of("/srv/applogger-1.0"), bad.problems().get(0).path());
    }

    @Test
    public void missingFileIsReported() {
        FakeFileFacts facts = new FakeFileFacts().missing(CONFIG.toString());
        PosixTrust.Result result = PosixTrust.check(facts, false, JAVA, JAR, CONFIG);
        Assert.isFalse(result.trusted(), "missing");
        Assert.contains(result.problems().get(0).reason(), "cannot be resolved");
    }

    @Test
    public void symbolicModes() {
        Assert.eq("rwxrwxrwt", PosixTrust.symbolic(01777));
        Assert.eq("rw-r--r--", PosixTrust.symbolic(0644));
        Assert.eq("rwsr-xr-x", PosixTrust.symbolic(04755));
        Assert.eq("rwxr-sr-T", PosixTrust.symbolic(03754));
    }

    // ------------------------------------------------------------------ trust check in the CLI

    private static Fixture rootLinux() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.runner.on("id -u", 0, "0\n");
        return f;
    }

    @Test
    public void systemInstallRefusesUntrustedFiles() {
        Fixture f = rootLinux();
        f.facts.set(f.ctx.appJar, 1000, 1000, 0644);
        Assert.eq(1, f.run("install", "--scope", "system", "--config", f.config.toString()));
        Assert.contains(f.err(), "Refusing to install a system service");
        Assert.contains(f.err(), f.ctx.appJar + " - is not owned by root (owner uid 1000");
        Assert.contains(f.err(), "--force");
        Assert.eq(List.of(), f.commands());
        Assert.isFalse(Files.exists(f.real(Path.of("/etc/systemd/system/applogger.service"))), "no unit");
    }

    @Test
    public void forceInstallsWithWarning() {
        Fixture f = rootLinux();
        f.facts.set(f.ctx.appJar, 1000, 1000, 0644);
        Assert.eq(0, f.run("install", "--scope", "system", "--force", "--config", f.config.toString()), f.all());
        Assert.contains(f.err(), "WARNING: these files are not safe for a system service:");
        Assert.contains(f.err(), f.ctx.appJar.toString());
        Assert.isTrue(Files.exists(f.real(Path.of("/etc/systemd/system/applogger.service"))), "unit written");
        Assert.contains(f.out(), "Runs as:    root");
    }

    @Test
    public void dryRunAndPrintWarnButStillShow() {
        Fixture f = rootLinux();
        f.facts.set(f.ctx.appJar, 1000, 1000, 0644);
        Assert.eq(0, f.run("install", "--dry-run", "--scope", "system", "--config", f.config.toString()), f.all());
        Assert.contains(f.err(), "WARNING: these files are not safe");
        Assert.contains(f.out(), "ExecStart=");
        Fixture p = rootLinux();
        p.facts.set(p.ctx.appJar, 1000, 1000, 0644);
        Assert.eq(0, p.run("print", "--scope", "system", "--config", p.config.toString()), p.all());
        Assert.contains(p.err(), "WARNING: these files are not safe");
        Assert.contains(p.out(), "[Service]");
    }

    @Test
    public void definitionUsesRealPaths() throws Exception {
        Fixture f = rootLinux();
        f.facts.link("/opt/app logger", "/srv/app-logger-0.1.0");
        Assert.eq(0, f.run("install", "--scope", "system", "--config", f.config.toString()), f.all());
        String unit = Files.readString(f.real(Path.of("/etc/systemd/system/applogger.service")), StandardCharsets.UTF_8);
        Assert.contains(unit, "ExecStart=/srv/app-logger-0.1.0/runtime/bin/java ");
        Assert.contains(unit, "-jar /srv/app-logger-0.1.0/lib/applogger.jar run");
    }

    @Test
    public void macosSystemInstallChecksTrustToo() {
        Fixture f = new Fixture(Platform.OS.MACOS);
        f.runner.on("id -u", 0, "0\n");
        f.facts.set(f.config, 501, 20, 0644);
        Assert.eq(1, f.run("install", "--scope", "system", "--config", f.config.toString()));
        Assert.contains(f.err(), f.config + " - is not owned by root");
        Assert.contains(f.err(), "root:wheel");
        Assert.eq(List.of(), f.commands());
    }

    @Test
    public void userScopeAndControlCommandsAreNotChecked() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.facts.defaultFacts = new FileFacts.Facts(true, false, 1000, 1000, 0777);
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        Assert.notContains(f.err(), "WARNING");
        Fixture s = rootLinux();
        s.facts.defaultFacts = new FileFacts.Facts(true, false, 1000, 1000, 0777);
        Temp.file(s.real(Path.of("/etc/systemd/system")), "applogger.service", "[Unit]\n");
        Assert.eq(0, s.run("stop", "--scope", "system"), s.all());
        Assert.eq(0, s.run("uninstall", "--scope", "system"), s.all());
        Assert.notContains(s.err(), "not safe");
    }

    @Test
    public void systemScopeConfigLookupIgnoresWorkingDirectoryAndUserConfig() throws Exception {
        Fixture f = rootLinux();   // ./applogger.conf exists in the working directory
        Temp.file(f.home.resolve(".config").resolve("applogger"), "applogger.conf", "");
        Assert.eq(2, f.run("install", "--scope", "system"));
        Assert.contains(f.err(), "No config file found for a system service");
        Assert.contains(f.err(), "never ./applogger.conf or your user config");
        Assert.contains(f.err(), "Put the config in " + Path.of("/etc/applogger") + " (owned by root) or pass --config FILE.");
        Assert.eq(f.config, ConfigLookup.find(f.ctx, null, Scope.USER));
        Assert.isNull(ConfigLookup.find(f.ctx, null, Scope.SYSTEM), "system scope");

        Temp.file(f.real(Path.of("/etc/applogger")), "applogger.conf", "[server]\n");
        Assert.eq(Path.of("/etc/applogger/applogger.conf"), ConfigLookup.find(f.ctx, null, Scope.SYSTEM));
        f.ctx.appHome = Temp.dir();
        Temp.file(f.ctx.appHome.resolve("conf"), "applogger.conf", "");
        Assert.contains(String.valueOf(ConfigLookup.candidates(f.ctx, Scope.SYSTEM)), "conf");
        Assert.eq(2, ConfigLookup.candidates(f.ctx, Scope.SYSTEM).size(), "env unset: system config dir + appHome/conf");
    }

    // ------------------------------------------------------------------ Windows warnings

    private static Map<String, String> windowsEnv() {
        Map<String, String> env = new HashMap<>();
        env.put("ProgramFiles", "C:\\Program Files");
        env.put("ProgramFiles(x86)", "C:\\Program Files (x86)");
        env.put("SystemRoot", "C:\\Windows");
        env.put("ProgramData", "C:\\ProgramData");
        return env;
    }

    @Test
    public void windowsSafeLocationsOnlyWarnAboutProgramData() {
        List<String> warnings = WindowsTrust.warnings(windowsEnv()::get,
                Path.of("C:\\Program Files\\App Logger\\runtime\\bin\\java.exe"),
                Path.of("c:\\program files\\App Logger\\lib\\applogger.jar"),
                Path.of("C:\\ProgramData\\AppLogger\\applogger.conf"));
        Assert.eq(2, warnings.size(), String.valueOf(warnings));
        Assert.contains(warnings.get(0), "WARNING: C:\\ProgramData\\AppLogger is outside Program Files");
        Assert.contains(warnings.get(1), "is under C:\\ProgramData, which Users can read by default");
        Assert.eq(List.of(), WindowsTrust.warnings(windowsEnv()::get,
                Path.of("C:\\Program Files\\App Logger\\runtime\\bin\\java.exe"),
                Path.of("C:\\Program Files (x86)\\App Logger\\lib\\applogger.jar"),
                Path.of("C:\\Windows\\System32\\config\\applogger.conf")));
    }

    @Test
    public void windowsUnsafeFoldersAreNamed() {
        List<String> warnings = WindowsTrust.warnings(windowsEnv()::get,
                Path.of("C:\\tools\\applogger\\runtime\\bin\\java.exe"),
                Path.of("C:\\tools\\applogger\\lib\\applogger.jar"),
                Path.of("C:\\Users\\siri\\cfg\\applogger.conf"));
        Assert.eq(3, warnings.size(), String.valueOf(warnings));
        Assert.contains(warnings.get(0), "C:\\tools\\applogger\\runtime\\bin is outside Program Files");
        Assert.contains(warnings.get(0), "runs as LocalSystem, so only Administrators must be able to modify");
        Assert.contains(warnings.get(0), "folders created directly under C:\\ and user profiles are writable");
        Assert.contains(warnings.get(1), "C:\\tools\\applogger\\lib");
        Assert.contains(warnings.get(2), "C:\\Users\\siri\\cfg");
        Assert.contains(warnings.get(2), "icacls");
        // a prefix that is not a folder boundary is not "inside"
        Assert.eq(1, WindowsTrust.warnings(windowsEnv()::get, null,
                Path.of("C:\\Program Files Evil\\applogger.jar"), null).size());
    }

    @Test
    public void windowsSystemInstallPrintsWarnings() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.env.putAll(windowsEnv());
        f.runner.on("whoami /groups", 0, "S-1-16-12288\n");
        Assert.eq(0, f.run("install", "--scope", "system", "--mode", "task", "--config", f.config.toString()), f.all());
        Assert.contains(f.err(), "WARNING: " + Text.windowsPath(f.config.getParent()) + " is outside Program Files");
        Assert.notContains(f.err(), "App Logger\\lib is outside");
        Assert.contains(f.out(), "Runs as:    LocalSystem");
        Fixture u = new Fixture(Platform.OS.WINDOWS);
        u.env.putAll(windowsEnv());
        Assert.eq(0, u.run("install", "--config", u.config.toString()), u.all());
        Assert.notContains(u.err(), "WARNING");
        Assert.contains(u.out(), "Runs as:    siri (you)");
    }

    // ------------------------------------------------------------------ --run-as

    @Test
    public void runAsRendering() {
        ServiceSpec base = RenderersTest.unix(Scope.SYSTEM, "applogger", "/etc/applogger/applogger.conf",
                "/Library/Logs/AppLogger/applogger.log");
        ServiceSpec user = new ServiceSpec(base.name(), base.scope(), base.java(), base.javaw(), base.jvmArgs(),
                base.appJar(), base.configFile(), base.logFile(), base.workingDir(), base.description(), "applogger", null);
        ServiceSpec both = new ServiceSpec(base.name(), base.scope(), base.java(), base.javaw(), base.jvmArgs(),
                base.appJar(), base.configFile(), base.logFile(), base.workingDir(), base.description(), "applogger", "adm");
        Assert.notContains(SystemdUnit.render(base), "User=");
        Assert.contains(SystemdUnit.render(user), "WorkingDirectory=/etc/applogger\nUser=applogger\nRestart=");
        Assert.notContains(SystemdUnit.render(user), "Group=");
        Assert.contains(SystemdUnit.render(both), "\nUser=applogger\nGroup=adm\n");
        Assert.notContains(LaunchdPlist.render(base), "UserName");
        Assert.contains(LaunchdPlist.render(user), "<key>UserName</key>\n  <string>applogger</string>\n");
        Assert.notContains(LaunchdPlist.render(user), "GroupName");
        Assert.contains(LaunchdPlist.render(both), "<key>GroupName</key>\n  <string>adm</string>\n");
    }

    @Test
    public void runAsInstall() throws Exception {
        Fixture f = rootLinux();
        Assert.eq(0, f.run("install", "--scope", "system", "--run-as=applogger:adm", "--config", f.config.toString()),
                f.all());
        String unit = Files.readString(f.real(Path.of("/etc/systemd/system/applogger.service")), StandardCharsets.UTF_8);
        Assert.contains(unit, "\nUser=applogger\nGroup=adm\n");
        Assert.contains(f.out(), "Runs as:    applogger:adm");
        Assert.contains(f.out(), "Note: account applogger must be able to read " + f.config);

        Fixture m = new Fixture(Platform.OS.MACOS);
        m.runner.on("id -u", 0, "0\n");
        Assert.eq(0, m.run("install", "--scope", "system", "--run-as", "_applogger", "--config", m.config.toString()),
                m.all());
        String plist = Files.readString(m.real(Path.of("/Library/LaunchDaemons/com.yarlis.applogger.plist")),
                StandardCharsets.UTF_8);
        Assert.contains(plist, "<key>UserName</key>\n  <string>_applogger</string>");
        Assert.contains(m.out(), "Runs as:    _applogger");
    }

    @Test
    public void runAsUsageErrors() {
        String[][] cases = {
                {"install", "--run-as", "applogger"},                                  // user scope
                {"install", "--scope", "system", "--run-as", "1bad"},
                {"install", "--scope", "system", "--run-as", "a:b:c"},
                {"install", "--scope", "system", "--run-as", "a:"},
                {"install", "--scope", "system", "--run-as", "x234567890123456789012345678901234"},
                {"status", "--scope", "system", "--run-as", "applogger"},
                {"status", "--force"},
                {"install", "--force=yes"},
        };
        for (String[] args : cases) {
            Fixture f = rootLinux();
            Assert.eq(2, f.run(args), String.join(" ", args) + "\n" + f.all());
        }
        Fixture w = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(2, w.run("install", "--scope", "system", "--run-as", "svc", "--config", w.config.toString()));
        Assert.contains(w.err(), "LocalSystem");
    }

    // ------------------------------------------------------------------ helper programs by absolute path

    @Test
    public void resolvesWindowsProgramsToSystem32() {
        Path root = Path.of("C:\\Windows");
        Path system32 = root.resolve("System32");
        Set<Path> present = Set.of(system32.resolve("whoami.exe"), system32.resolve("schtasks.exe"),
                system32.resolve("sc.exe"), system32.resolve("cmd.exe"),
                system32.resolve("WindowsPowerShell").resolve("v1.0").resolve("powershell.exe"));
        Map<String, String> env = Map.of("SystemRoot", "C:\\Windows");
        Assert.eq(system32.resolve("whoami.exe").toString(), Programs.resolve("whoami", Platform.OS.WINDOWS, env::get, present::contains));
        Assert.eq(system32.resolve("schtasks.exe").toString(), Programs.resolve("SCHTASKS", Platform.OS.WINDOWS, env::get, present::contains));
        Assert.eq(system32.resolve("sc.exe").toString(), Programs.resolve("sc.exe", Platform.OS.WINDOWS, env::get, present::contains));
        Assert.eq(system32.resolve("cmd.exe").toString(), Programs.resolve("cmd", Platform.OS.WINDOWS, env::get, present::contains));
        Assert.eq(system32.resolve("WindowsPowerShell").resolve("v1.0").resolve("powershell.exe").toString(),
                Programs.resolve("powershell.exe", Platform.OS.WINDOWS, env::get, present::contains));
        Assert.eq("notepad", Programs.resolve("notepad", Platform.OS.WINDOWS, env::get, present::contains));
        Assert.eq("whoami", Programs.resolve("whoami", Platform.OS.WINDOWS, env::get, p -> false));
        Assert.eq("whoami", Programs.resolve("whoami", Platform.OS.WINDOWS, name -> null, present::contains));
        Assert.eq("C:\\x\\whoami.exe", Programs.resolve("C:\\x\\whoami.exe", Platform.OS.WINDOWS, env::get, present::contains));
    }

    @Test
    public void resolvesUnixProgramsToAbsolutePaths() {
        Set<Path> present = Set.of(Path.of("/bin/systemctl"), Path.of("/usr/bin/id"), Path.of("/bin/launchctl"));
        Assert.eq("/bin/systemctl", Programs.resolve("systemctl", Platform.OS.LINUX, n -> null, present::contains));
        Assert.eq("/usr/bin/id", Programs.resolve("id", Platform.OS.MACOS, n -> null, present::contains));
        Assert.eq("/bin/launchctl", Programs.resolve("launchctl", Platform.OS.MACOS, n -> null, present::contains));
        Assert.eq("/usr/bin/systemctl", Programs.resolve("systemctl", Platform.OS.LINUX, n -> null,
                p -> p.equals(Path.of("/usr/bin/systemctl"))));
        Assert.eq("systemctl", Programs.resolve("systemctl", Platform.OS.LINUX, n -> null, p -> false));
        Assert.eq("journalctl", Programs.resolve("journalctl", Platform.OS.LINUX, n -> null, present::contains));
    }

    @Test
    public void commandsRunByAbsolutePath() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Temp.file(f.real(Path.of("/usr/bin")), "systemctl", "");
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        Assert.eq(List.of("/usr/bin/systemctl --user daemon-reload", "/usr/bin/systemctl --user enable --now applogger.service"),
                f.commands());

        Fixture w = new Fixture(Platform.OS.WINDOWS);
        Path systemRoot = Temp.dir();
        Path system32 = systemRoot.resolve("System32");
        Temp.file(system32, "whoami.exe", "");
        Temp.file(system32, "schtasks.exe", "");
        Temp.file(system32.resolve("WindowsPowerShell").resolve("v1.0"), "powershell.exe", "");
        w.env.put("SystemRoot", systemRoot.toString());
        w.runner.on("Get-ScheduledTask", 0, "Running\n");
        Assert.eq(0, w.run("status"), w.all());
        Assert.isTrue(w.runner.calls.get(0).get(0).equals(
                system32.resolve("WindowsPowerShell").resolve("v1.0").resolve("powershell.exe").toString()), w.all());
        Assert.contains(w.commands().get(0), "PS> ");   // still recognised as PowerShell
        Assert.eq(0, w.run("stop"), w.all());
        Assert.isTrue(w.joined().contains(system32.resolve("schtasks.exe") + " /End /TN \\AppLogger\\applogger"), w.all());
    }

    // ------------------------------------------------------------------ Windows definitions

    @Test
    public void windowsDefinitionsHardening() {
        ServiceSpec system = RenderersTest.windows(Scope.SYSTEM, "e2e", "C:\\ProgramData\\AppLogger\\applogger.conf",
                "C:\\ProgramData\\AppLogger\\logs\\e2e.log");
        ServiceSpec user = RenderersTest.windows(Scope.USER, "e2e", "C:\\Users\\siri\\applogger.conf",
                "C:\\Users\\siri\\AppData\\Local\\AppLogger\\logs\\e2e.log");
        String script = WindowsServiceScript.render(system);
        Assert.contains(script, "$flag = & \"$env:SystemRoot\\System32\\sc.exe\" failureflag $name 1\n");
        Assert.isTrue(script.indexOf("failureflag") > script.indexOf(" failure $name")
                && script.indexOf("failureflag") < script.indexOf("Start-Service -Name $name"), "failureflag order");
        Assert.notContains(script, "& sc.exe");
        Assert.contains(WindowsServiceScript.binaryPath(system), "-Dfile.encoding=UTF-8 -Xrs -jar ");
        Assert.contains(WindowsTaskXml.arguments(system), "-Dfile.encoding=UTF-8 -Xrs -jar ");
        Assert.notContains(WindowsTaskXml.arguments(user), "-Xrs");
        Assert.contains(WindowsServiceScript.uninstall("AppLogger-e2e"), "& \"$env:SystemRoot\\System32\\sc.exe\" delete $name");
    }

    @Test
    public void taskXmlTempFileHasRandomNameAndIsDeleted() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        List<Path> seen = new ArrayList<>();
        f.runner.observer = command -> {
            int i = command.indexOf("/XML");
            if (i > 0) {
                Path file = Path.of(command.get(i + 1));
                Assert.isTrue(Files.isRegularFile(file), "exists while schtasks runs");
                seen.add(file);
            }
        };
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        Assert.eq(2, seen.size());
        for (Path file : seen) {
            String name = file.getFileName().toString();
            Assert.isTrue(name.startsWith("applogger-task-") && name.endsWith(".xml"), name);
            Assert.notContains(name, String.valueOf(ProcessHandle.current().pid()) + ".xml");
            Assert.isFalse(Files.exists(file), "deleted: " + file);
        }
        Assert.isFalse(seen.get(0).equals(seen.get(1)), "random names differ");

        Fixture g = new Fixture(Platform.OS.WINDOWS);
        g.runner.on("schtasks /Create", 1, "ERROR: boom\n");
        List<Path> failed = new ArrayList<>();
        g.runner.observer = command -> {
            int i = command.indexOf("/XML");
            if (i > 0) {
                failed.add(Path.of(command.get(i + 1)));
            }
        };
        Assert.eq(1, g.run("install", "--config", g.config.toString()));
        Assert.isFalse(Files.exists(failed.get(0)), "deleted after failure");

        Fixture d = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(0, d.run("install", "--dry-run", "--config", d.config.toString()), d.all());
        Assert.contains(d.out(), "would write a temporary file");
        Assert.contains(d.out(), "applogger-task-<random>.xml");
    }
}
