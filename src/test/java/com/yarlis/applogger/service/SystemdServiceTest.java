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
import java.util.List;

/** Linux / systemd command sequences against a fake runner. */
public class SystemdServiceTest {

    private static Path userUnit(Fixture f, String name) {
        return f.home.resolve(".config").resolve("systemd").resolve("user").resolve(name + ".service");
    }

    private static Path systemUnit(Fixture f, String name) {
        return f.real(Path.of("/etc/systemd/system/" + name + ".service"));
    }

    @Test
    public void installUserScope() throws Exception {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        Assert.eq(List.of("systemctl --user daemon-reload", "systemctl --user enable --now applogger.service"),
                f.commands());
        String unit = Files.readString(userUnit(f, "applogger"), StandardCharsets.UTF_8);
        Assert.contains(unit, "--config \"" + Text.unixPath(f.config) + "\"");
        Assert.contains(unit, "WantedBy=default.target");
        Assert.contains(f.out(), "Installed App Logger service 'applogger' as a systemd user unit");
        Assert.contains(f.out(), "Definition: " + userUnit(f, "applogger"));
        Assert.contains(f.out(), "journalctl --user-unit applogger.service -f");
        Assert.contains(f.out(), "http://127.0.0.1:18765/api/v1/health");
        Assert.contains(f.out(), "Uninstall:  applogger service uninstall");
        Assert.contains(f.out(), "loginctl enable-linger siri");
    }

    @Test
    public void installHonoursXdgConfigHome() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Path xdg = Temp.dir();
        f.env.put("XDG_CONFIG_HOME", xdg.toString());
        Assert.eq(0, f.run("install", "--name", "e2e", "--config", f.config.toString()), f.all());
        Assert.isTrue(Files.isRegularFile(xdg.resolve("systemd/user/e2e.service")), f.all());
        Assert.contains(f.joined(), "enable --now e2e.service");
    }

    @Test
    public void reinstallRestarts() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        f.runner.calls.clear();
        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        Assert.eq(List.of("systemctl --user daemon-reload", "systemctl --user enable --now applogger.service",
                "systemctl --user restart applogger.service"), f.commands());
    }

    @Test
    public void systemScopeNeedsRoot() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(1, f.run("install", "--scope", "system", "--config", f.config.toString()));
        Assert.contains(f.err(), "needs root");
        Assert.contains(f.err(), "sudo " + Text.sh(f.ctx.java.toString()) + " -jar " + Text.sh(f.ctx.appJar.toString())
                + " service install --scope system --config ");
        Assert.eq(List.of("id -u"), f.commands());
        Assert.isFalse(Files.exists(systemUnit(f, "applogger")), "nothing written");
    }

    @Test
    public void systemScopeSudoHintUsesReleaseLauncher() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.ctx.appHome = Path.of("/opt/app logger");
        Assert.eq(1, f.run("install", "--scope=system", "--config", f.config.toString()));
        Assert.contains(f.err(), "sudo " + Text.sh(Path.of("/opt/app logger/bin/applogger").toString())
                + " service install --scope=system --config ");
    }

    @Test
    public void installSystemScopeAsRoot() throws Exception {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.runner.on("id -u", 0, "0\n");
        Assert.eq(0, f.run("install", "--scope", "system", "--name", "e2e", "--config", f.config.toString()), f.all());
        Assert.eq(List.of("id -u", "systemctl daemon-reload", "systemctl enable --now e2e.service"), f.commands());
        String unit = Files.readString(systemUnit(f, "e2e"), StandardCharsets.UTF_8);
        Assert.contains(unit, "ProtectSystem=full");
        Assert.contains(unit, "WantedBy=multi-user.target");
        Assert.contains(f.out(), "journalctl -u e2e.service -f");
        Assert.contains(f.out(), "sudo applogger service uninstall --scope system --name e2e");
        Assert.notContains(f.out(), "enable-linger");
    }

    @Test
    public void failingStepReportsCommandOutputAndNextStep() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.runner.on("enable --now", 1, "Failed to enable unit: Unit file applogger.service is masked.\n");
        Assert.eq(1, f.run("install", "--config", f.config.toString()));
        Assert.contains(f.err(), "Enabling and starting applogger.service failed (exit code 1)");
        Assert.contains(f.err(), "command: systemctl --user enable --now applogger.service");
        Assert.contains(f.err(), "Unit file applogger.service is masked.");
        Assert.contains(f.err(), "journalctl --user-unit applogger.service -n 50");
    }

    @Test
    public void userBusProblemSuggestsLinger() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.runner.on("daemon-reload", 1, "Failed to connect to bus: No medium found\n");
        Assert.eq(1, f.run("install", "--config", f.config.toString()));
        Assert.contains(f.err(), "XDG_RUNTIME_DIR=/run/user/$(id -u)");
        Assert.eq(1, f.commands().size());
    }

    @Test
    public void withoutSystemd() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        f.ctx.systemd = Boolean.FALSE;
        Assert.eq(1, f.run("install", "--config", f.config.toString()));
        Assert.contains(f.err(), "systemd is not running");
        Assert.contains(f.err(), "applogger service print");
        Assert.contains(f.err(), "nohup applogger run");
        Assert.eq(List.of(), f.commands());
        Fixture p = new Fixture(Platform.OS.LINUX);
        p.ctx.systemd = Boolean.FALSE;
        Assert.eq(0, p.run("print"));
        Assert.contains(p.out(), "ExecStart=");
    }

    @Test
    public void statusExitCodes() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(4, f.run("status"), f.all());
        Assert.contains(f.out(), "State:      not installed");
        Assert.eq(List.of(), f.commands());

        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        f.runner.on("is-active", 0, "active\n").on("is-enabled", 0, "enabled\n");
        Assert.eq(0, f.run("status"), f.all());
        Assert.contains(f.out(), "State:      running (active, enabled)");
        Assert.contains(f.out(), "Logs:       journalctl --user-unit applogger.service -f");
        Assert.contains(f.out(), "check http://127.0.0.1:18765/api/v1/health");

        f.runner.on("is-active", 3, "inactive\n");
        Assert.eq(3, f.run("status"));
        f.runner.on("is-active", 3, "failed\n");
        Assert.eq(3, f.run("status"));
        f.runner.on("is-active", 1, "weird\n");
        Assert.eq(1, f.run("status"));
    }

    @Test
    public void controlCommands() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(1, f.run("start"));
        Assert.contains(f.err(), "is not installed");
        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        f.runner.calls.clear();
        Assert.eq(0, f.run("stop"));
        Assert.eq(0, f.run("start"));
        Assert.eq(0, f.run("restart"));
        Assert.eq(List.of("systemctl --user stop applogger.service", "systemctl --user start applogger.service",
                "systemctl --user restart applogger.service"), f.commands());
        f.runner.on("--user start", 1, "Job failed. See journalctl.\n");
        Assert.eq(1, f.run("start"));
        Assert.contains(f.err(), "Job failed.");
    }

    @Test
    public void uninstall() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("uninstall"));
        Assert.contains(f.out(), "not installed; nothing to do");
        Assert.eq(0, f.run("install", "--config", f.config.toString()));
        f.runner.calls.clear();
        Assert.eq(0, f.run("uninstall"), f.all());
        Assert.eq(List.of("systemctl --user disable --now applogger.service", "systemctl --user daemon-reload",
                "systemctl --user reset-failed applogger.service"), f.commands());
        Assert.isFalse(Files.exists(userUnit(f, "applogger")), "unit removed");
        Assert.eq(4, f.run("status"));
    }

    @Test
    public void uninstallSystemScopeNeedsRoot() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Temp.file(systemUnit(f, "applogger").getParent(), "applogger.service", "[Unit]\n");
        Assert.eq(1, f.run("uninstall", "--scope", "system"));
        Assert.contains(f.err(), "sudo");
        Assert.isTrue(Files.exists(systemUnit(f, "applogger")), "kept");
    }

    @Test
    public void dryRunAndPrintChangeNothing() {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("install", "--dry-run", "--config", f.config.toString()), f.all());
        Assert.contains(f.out(), "Dry run: nothing will be changed.");
        Assert.contains(f.out(), "ExecStart=");
        Assert.contains(f.out(), "would write " + userUnit(f, "applogger"));
        Assert.contains(f.out(), "would run: systemctl --user enable --now applogger.service");
        Assert.eq(List.of(), f.commands());
        Assert.isFalse(Files.exists(userUnit(f, "applogger")), "nothing written");

        Fixture s = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, s.run("install", "--dry-run", "--scope", "system", "--config", s.config.toString()), s.all());
        Assert.contains(s.out(), "note: A system service needs root privileges.");
        Assert.eq(List.of("id -u"), s.commands());
        Assert.isFalse(Files.exists(systemUnit(s, "applogger")), "nothing written");

        Fixture p = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, p.run("print", "--scope", "system"));
        Assert.isTrue(p.out().startsWith("# App Logger service"), p.out());
        Assert.contains(p.err(), "# systemd system unit - " + Path.of("/etc/systemd/system/applogger.service"));
        Assert.eq(List.of(), p.commands());
    }
}
