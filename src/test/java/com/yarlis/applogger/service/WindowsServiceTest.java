/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Windows (Task Scheduler and native service) command sequences against a fake runner. */
public class WindowsServiceTest {

    private static final String ELEVATED_GROUPS = "GROUP INFORMATION\n"
            + "Mandatory Label\\High Mandatory Level Label S-1-16-12288\n";

    /** Captures the XML file passed to schtasks /Create while it still exists. */
    private static List<String> captureXml(Fixture f) {
        List<String> captured = new ArrayList<>();
        f.runner.observer = command -> {
            int i = command.indexOf("/XML");
            if (i > 0) {
                try {
                    byte[] bytes = Files.readAllBytes(Path.of(command.get(i + 1)));
                    Assert.eq(0xFF, bytes[0] & 0xFF);
                    Assert.eq(0xFE, bytes[1] & 0xFF);
                    captured.add(new String(Arrays.copyOfRange(bytes, 2, bytes.length), StandardCharsets.UTF_16LE));
                    captured.add(command.get(i + 1));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
        return captured;
    }

    private static List<String> withoutQueries(Fixture f) {
        return f.runner.mutating("whoami", "PS> $ErrorActionPreference = 'Stop'\n$ProgressPreference = 'SilentlyContinue'\n(Get-");
    }

    @Test
    public void installUserTask() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        List<String> xml = captureXml(f);
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        List<String> commands = f.commands();
        Assert.eq("whoami", commands.get(0));
        Assert.eq("schtasks /End /TN \\AppLogger\\applogger", commands.get(1));
        Assert.isTrue(commands.get(2).startsWith("schtasks /Create /TN \\AppLogger\\applogger /XML "), commands.get(2));
        Assert.isTrue(commands.get(2).endsWith(" /F"), commands.get(2));
        Assert.eq("schtasks /Run /TN \\AppLogger\\applogger", commands.get(3));
        Assert.eq(4, commands.size());
        Assert.eq(2, xml.size());
        Assert.contains(xml.get(0), "<UserId>corp\\siri</UserId>");
        Assert.contains(xml.get(0), "<LogonTrigger>");
        Assert.contains(xml.get(0), "javaw.exe</Command>");
        Assert.contains(xml.get(0), "\r\n");
        Assert.contains(xml.get(0), "--config &quot;" + Text.windowsPath(f.config) + "&quot;");
        Assert.contains(xml.get(0), "--log-file &quot;" + Text.windowsPath(
                f.home.resolve("AppData").resolve("Local").resolve("AppLogger").resolve("logs").resolve("applogger.log"))
                + "&quot;");
        Assert.isFalse(Files.exists(Path.of(xml.get(1))), "temp XML deleted");
        Assert.contains(f.out(), "Task Scheduler task (at logon)");
        Assert.contains(f.out(), "Get-Content -Wait -Tail 50 '");
        Assert.contains(f.out(), "Uninstall:  applogger service uninstall");
    }

    @Test
    public void createFailureStillDeletesTempFile() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        List<String> xml = captureXml(f);
        f.runner.on("schtasks /Create", 1, "ERROR: Access is denied.\n");
        Assert.eq(1, f.run("install", "--config", f.config.toString()));
        Assert.contains(f.err(), "Registering scheduled task \\AppLogger\\applogger failed (exit code 1)");
        Assert.contains(f.err(), "ERROR: Access is denied.");
        Assert.isFalse(Files.exists(Path.of(xml.get(1))), "temp XML deleted");
        Assert.isFalse(f.joined().contains("/Run"), "not started");
    }

    @Test
    public void systemScopeNeedsElevation() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(1, f.run("install", "--scope", "system", "--config", f.config.toString()));
        Assert.contains(f.err(), "administrator rights");
        Assert.contains(f.err(), "Run as administrator");
        Assert.contains(f.err(), "service install --scope system --config");
        Assert.eq(List.of("whoami /groups", "whoami /groups"), f.commands());
    }

    @Test
    public void systemScopeNativeService() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.ctx.nativeSupported = true;
        f.runner.on("whoami /groups", 0, ELEVATED_GROUPS);
        Assert.eq(0, f.run("install", "--scope", "system", "--name", "e2e", "--config", f.config.toString()), f.all());
        List<String> commands = f.commands();
        Assert.eq(List.of("whoami /groups"), commands.subList(0, 1));
        // Elevated: looks for a Task Scheduler installation to replace, then installs.
        Assert.contains(commands.get(1), "Get-ScheduledTask -TaskPath '\\AppLogger\\' -TaskName 'e2e'");
        Assert.eq(4, commands.size());
        String script = commands.get(3);
        Assert.isTrue(script.startsWith("PS> $ErrorActionPreference = 'Stop'"), script);
        Assert.contains(script, "$name = 'AppLogger-e2e'");
        Assert.contains(script, "New-Service -Name $name -BinaryPathName '\"C:\\Program Files\\App Logger\\runtime\\bin\\java.exe\""
                + " --enable-native-access=ALL-UNNAMED");
        Assert.contains(script, "service run-native --name AppLogger-e2e --config \"" + Text.windowsPath(f.config) + "\"");
        Assert.contains(script, "-DisplayName 'App Logger (e2e)'");
        Assert.contains(script, "& \"$env:SystemRoot\\System32\\sc.exe\" failure $name reset= 86400");
        Assert.contains(f.out(), "as a Windows service");
        Assert.contains(f.out(), "Windows service AppLogger-e2e (services.msc)");
    }

    @Test
    public void systemScopeTaskWhenNativeUnsupported() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.runner.on("whoami /groups", 0, "Mandatory Label\\System Mandatory Level Label S-1-16-16384\n");
        List<String> xml = captureXml(f);
        Assert.eq(0, f.run("install", "--scope", "system", "--config", f.config.toString()), f.all());
        Assert.contains(xml.get(0), "<BootTrigger>");
        Assert.contains(xml.get(0), "<UserId>S-1-5-18</UserId>");
        Assert.contains(xml.get(0), "java.exe</Command>");
        Assert.contains(f.out(), "Task Scheduler task (at boot, as SYSTEM)");
    }

    @Test
    public void nativeInstallFailureExplainsNextSteps() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.ctx.nativeSupported = true;
        f.runner.on("whoami /groups", 0, ELEVATED_GROUPS);
        f.runner.on("New-Service", 1, "Start-Service : Service 'App Logger (AppLogger)' cannot be started\n");
        Assert.eq(1, f.run("install", "--scope", "system", "--config", f.config.toString()));
        Assert.contains(f.err(), "Installing Windows service AppLogger failed (exit code 1)");
        Assert.contains(f.err(), "cannot be started");
        Assert.contains(f.err(), "Event Viewer");
        Assert.contains(f.err(), "--mode task");
        Assert.contains(f.err(), "command: powershell.exe -EncodedCommand <$name = 'AppLogger';");
    }

    @Test
    public void modeSelectionMatrix() throws Exception {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        ServiceSpec probe = ServiceCli.spec(f.ctx, new ServiceCli.Options(), f.config);
        f.ctx.nativeSupported = true;
        Assert.isTrue(select(f, Scope.USER, ServiceManagers.Mode.AUTO, true, probe) instanceof WindowsTaskServiceManager, "user auto");
        Assert.isTrue(select(f, Scope.USER, ServiceManagers.Mode.TASK, true, probe) instanceof WindowsTaskServiceManager, "user task");
        Assert.isTrue(select(f, Scope.SYSTEM, ServiceManagers.Mode.AUTO, true, probe) instanceof WindowsNativeServiceManager, "system auto");
        Assert.isTrue(select(f, Scope.SYSTEM, ServiceManagers.Mode.NATIVE, true, probe) instanceof WindowsNativeServiceManager, "system native");
        Assert.isTrue(select(f, Scope.SYSTEM, ServiceManagers.Mode.TASK, true, probe) instanceof WindowsTaskServiceManager, "system task");
        ServiceException userNative = Assert.throwsType(ServiceException.class,
                () -> select(f, Scope.USER, ServiceManagers.Mode.NATIVE, true, probe));
        Assert.eq(2, userNative.exitCode());

        f.ctx.nativeSupported = false;
        Assert.isTrue(select(f, Scope.SYSTEM, ServiceManagers.Mode.AUTO, true, probe) instanceof WindowsTaskServiceManager, "fallback");
        ServiceException unsupported = Assert.throwsType(ServiceException.class,
                () -> select(f, Scope.SYSTEM, ServiceManagers.Mode.NATIVE, true, probe));
        Assert.eq(1, unsupported.exitCode());
        Assert.contains(unsupported.getMessage(), "Java 22");
        Assert.isTrue(select(f, Scope.SYSTEM, ServiceManagers.Mode.NATIVE, false, probe) instanceof WindowsNativeServiceManager,
                "native manageable without support");

        // auto + system for non-install commands: manage whatever exists
        f.runner.on(").Status", 0, "Running\n");
        Assert.isTrue(select(f, Scope.SYSTEM, ServiceManagers.Mode.AUTO, false, probe) instanceof WindowsNativeServiceManager, "probe native");
        f.runner.on(").Status", 0, "");
        f.runner.on("Get-ScheduledTask", 0, "Ready\n");
        Assert.isTrue(select(f, Scope.SYSTEM, ServiceManagers.Mode.AUTO, false, probe) instanceof WindowsTaskServiceManager, "probe task");

        Assert.isTrue(select(new Fixture(Platform.OS.LINUX), Scope.SYSTEM, null, true, probe) instanceof SystemdServiceManager, "linux");
        Assert.isTrue(select(new Fixture(Platform.OS.MACOS), Scope.USER, null, true, probe) instanceof LaunchdServiceManager, "mac");
        Assert.isNull(select(new Fixture(Platform.OS.OTHER), Scope.USER, null, true, probe), "other");
    }

    private static ServiceManager select(Fixture f, Scope scope, ServiceManagers.Mode mode, boolean defining,
                                         ServiceSpec probe) throws ServiceException {
        return ServiceManagers.select(f.ctx, scope, mode, defining, probe);
    }

    @Test
    public void taskStatusExitCodes() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(4, f.run("status"), f.all());
        Assert.contains(f.out(), "no scheduled task \\AppLogger\\applogger");
        f.runner.on("Get-ScheduledTask -TaskPath '\\AppLogger\\' -TaskName 'applogger'", 0, "Running\r\n");
        Assert.eq(0, f.run("status"), f.all());
        Assert.contains(f.out(), "State:      running (task state Running)");
        f.runner.on("Get-ScheduledTask", 0, "Ready\n");
        Assert.eq(3, f.run("status"));
        f.runner.on("Get-ScheduledTask", 1, "Get-ScheduledTask : boom\n");
        Assert.eq(1, f.run("status"));
        Assert.contains(f.out(), "boom");
    }

    @Test
    public void taskControlAndUninstall() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(1, f.run("start"));
        Assert.contains(f.err(), "is not installed");
        Assert.eq(0, f.run("uninstall"));
        Assert.contains(f.out(), "nothing to do");

        f.runner.on("Get-ScheduledTask", 0, "Running\n");
        f.runner.calls.clear();
        Assert.eq(0, f.run("stop"), f.all());
        Assert.eq(List.of("schtasks /End /TN \\AppLogger\\applogger"), withoutQueries(f));

        f.runner.on("Get-ScheduledTask", 0, "Ready\n");
        f.runner.calls.clear();
        Assert.eq(0, f.run("stop"), f.all());
        Assert.eq(List.of(), withoutQueries(f));
        Assert.eq(0, f.run("start"), f.all());
        Assert.eq(List.of("schtasks /Run /TN \\AppLogger\\applogger"), withoutQueries(f));

        f.runner.calls.clear();
        Assert.eq(0, f.run("uninstall"), f.all());
        Assert.eq(List.of("schtasks /End /TN \\AppLogger\\applogger", "schtasks /Delete /TN \\AppLogger\\applogger /F"),
                withoutQueries(f));

        f.runner.on("schtasks /Delete", 1, "ERROR: The system cannot find the file specified.\n");
        Assert.eq(1, f.run("uninstall"));
        Assert.contains(f.err(), "taskschd.msc");
    }

    @Test
    public void nativeControlAndUninstall() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.runner.on("whoami /groups", 0, ELEVATED_GROUPS);
        f.runner.on(").Status", 0, "Running\n");
        Assert.eq(0, f.run("status", "--scope", "system", "--name", "e2e"), f.all());
        Assert.contains(f.out(), "Windows service");
        f.runner.calls.clear();
        Assert.eq(0, f.run("stop", "--scope", "system", "--name", "e2e"), f.all());
        Assert.eq(0, f.run("start", "--scope", "system", "--name", "e2e"), f.all());
        Assert.eq(0, f.run("restart", "--scope", "system", "--name", "e2e"), f.all());
        Assert.eq(0, f.run("uninstall", "--scope", "system", "--name", "e2e", "--mode", "native"), f.all());
        String all = String.join("\n", withoutQueries(f));
        Assert.contains(all, "Stop-Service -Name 'AppLogger-e2e' -Force");
        Assert.contains(all, "Start-Service -Name 'AppLogger-e2e'");
        Assert.contains(all, "Restart-Service -Name 'AppLogger-e2e' -Force");
        Assert.contains(all, "& \"$env:SystemRoot\\System32\\sc.exe\" delete $name");

        f.runner.on(").Status", 0, "Stopped\n");
        Assert.eq(3, f.run("status", "--scope", "system", "--name", "e2e"));
        f.runner.on("whoami /groups", 0, "no admin here\n");
        Assert.eq(1, f.run("stop", "--scope", "system", "--name", "e2e"));
        Assert.contains(f.err(), "administrator rights");
    }

    @Test
    public void dryRunAndPrintChangeNothing() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.ctx.nativeSupported = true;
        Assert.eq(0, f.run("install", "--dry-run", "--scope", "system", "--config", f.config.toString()), f.all());
        Assert.contains(f.out(), "note: A system service needs administrator rights");
        Assert.contains(f.out(), "would run PowerShell (-EncodedCommand):");
        Assert.contains(f.out(), "New-Service -Name $name");
        Assert.eq(List.of("whoami /groups", "whoami /groups"), f.commands());

        Fixture t = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(0, t.run("install", "--dry-run", "--config", t.config.toString()), t.all());
        Assert.contains(t.out(), "would run: schtasks /Create /TN '\\AppLogger\\applogger' /XML ");
        Assert.contains(t.out(), "<LogonTrigger>");
        Assert.eq(List.of("whoami"), t.commands());
        try (var files = Files.list(t.ctx.tempDir)) {
            Assert.eq(0L, files.count(), "no temp file");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        Fixture p = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(0, p.run("print", "--mode", "task", "--scope", "system"));
        Assert.isTrue(p.out().startsWith("<?xml version=\"1.0\" encoding=\"UTF-16\"?>"), p.out());
        Assert.eq(List.of(), p.commands());
    }
}
