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
import java.util.List;

/** {@code service install --start always|on-demand|scheduled} on every OS. */
public final class StartModeTest {

    private static final String LABEL = "com.yarlis.applogger";
    private static final String ELEVATED = "Mandatory Label\\High Mandatory Level Label S-1-16-12288\n";

    private static Fixture mac() {
        Fixture f = new Fixture(Platform.OS.MACOS);
        f.runner.on("id -u", 0, "501\n");
        f.runner.on("launchctl bootout", 3, "Boot-out failed: 3: No such process\n");
        f.runner.on("launchctl print", 113, "Could not find service\n");
        return f;
    }

    private static Path agent(Fixture f) {
        return f.home.resolve("Library").resolve("LaunchAgents").resolve(LABEL + ".plist");
    }

    private static Path userUnit(Fixture f, String file) {
        return f.home.resolve(".config").resolve("systemd").resolve("user").resolve(file);
    }

    // ------------------------------------------------------------------ options

    @Test
    public void optionsAreChecked() {
        Fixture f = mac();
        Assert.eq(2, f.run("install", "--start", "sometimes", "--config", f.config.toString()));
        Assert.contains(f.err(), "Invalid --start 'sometimes': use always, on-demand or scheduled.");
        Assert.eq(2, f.run("install", "--start", "scheduled", "--config", f.config.toString()));
        Assert.contains(f.err(), "--start scheduled needs --window HH:MM-HH:MM");
        Assert.eq(2, f.run("install", "--start", "on-demand", "--window", "08:00-18:00", "--config", f.config.toString()));
        Assert.contains(f.err(), "--window only applies to --start scheduled (given: --start on-demand).");
        Assert.eq(2, f.run("install", "--days", "mon-fri", "--config", f.config.toString()));
        Assert.contains(f.err(), "--days only applies to --start scheduled (given: --start always).");
        Assert.eq(2, f.run("install", "--window", "8-18", "--config", f.config.toString()));
        Assert.contains(f.err(), "Invalid run window '8-18'");
        Assert.eq(2, f.run("start", "--start", "on-demand"));
        Assert.contains(f.err(), "--start is only valid with 'service install' and 'service print'.");
        Assert.eq(List.of(), f.commands());
    }

    @Test
    public void helpNamesTheThreeModes() {
        Fixture f = mac();
        Assert.eq(0, f.run("help"));
        Assert.contains(f.out(), "--start always|on-demand|scheduled");
        Assert.contains(f.out(), "--window HH:MM-HH:MM");
        Assert.contains(f.out(), "--days LIST");
    }

    // ------------------------------------------------------------------ launchd

    @Test
    public void launchdAlwaysIsUnchanged() throws Exception {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--start", "always", "--config", f.config.toString()), f.all());
        String text = Files.readString(agent(f), StandardCharsets.UTF_8);
        Assert.contains(text, "<key>RunAtLoad</key>\n  <true/>\n  <key>KeepAlive</key>\n  <true/>\n");
        Assert.notContains(text, "StartCalendarInterval");
        Assert.notContains(text, "--window");
        Assert.contains(f.joined(), "launchctl kickstart -k gui/501/" + LABEL);
        Assert.contains(f.out(), "and started it.");
        Assert.contains(f.out(), "Starts:     always: at login, and again if it stops unexpectedly");
    }

    @Test
    public void launchdOnDemandIsLoadedButNotStarted() throws Exception {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--start", "on-demand", "--config", f.config.toString()), f.all());
        String text = Files.readString(agent(f), StandardCharsets.UTF_8);
        Assert.contains(text, "<key>RunAtLoad</key>\n  <false/>\n");
        Assert.contains(text, "<key>KeepAlive</key>\n  <dict>\n    <key>Crashed</key>\n    <true/>\n  </dict>\n");
        // launchd treats SuccessfulExit as "run at load": that would start it at every login.
        Assert.notContains(text, "SuccessfulExit");
        Assert.notContains(text, "StartCalendarInterval");
        Assert.contains(f.joined(), "launchctl bootstrap gui/501 ");
        Assert.notContains(f.joined(), "kickstart");
        Assert.contains(f.out(), "It is not running.");
        Assert.contains(f.out(), "Starts:     on demand: only when you start it");
        Assert.contains(f.out(), "Start:      applogger service start");
        // 'service start' then runs it.
        f.runner.on("launchctl print gui/501/" + LABEL, 0, "state = not running\n");
        Assert.eq(0, f.run("start"), f.all());
        Assert.contains(f.joined(), "launchctl kickstart gui/501/" + LABEL);
    }

    @Test
    public void launchdScheduledGetsCalendarStartsAndTheWindow() throws Exception {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--window", "08:30-18:00", "--days", "mon,sun", "--config", f.config.toString()),
                f.all());
        String text = Files.readString(agent(f), StandardCharsets.UTF_8);
        Assert.contains(text, "    <string>--window</string>\n    <string>08:30-18:00</string>\n"
                + "    <string>--days</string>\n    <string>mon,sun</string>\n");
        Assert.contains(text, "<key>RunAtLoad</key>\n  <true/>\n");
        Assert.contains(text, "<key>SuccessfulExit</key>\n    <false/>");
        Assert.contains(text, "<key>StartCalendarInterval</key>\n  <array>\n"
                + "    <dict>\n      <key>Weekday</key>\n      <integer>1</integer>\n"
                + "      <key>Hour</key>\n      <integer>8</integer>\n"
                + "      <key>Minute</key>\n      <integer>30</integer>\n    </dict>\n"
                + "    <dict>\n      <key>Weekday</key>\n      <integer>0</integer>\n");
        Assert.contains(f.joined(), "launchctl kickstart -k gui/501/" + LABEL);
        Assert.contains(f.out(), "Starts:     scheduled: runs 08:30-18:00 (mon,sun), local time");

        Fixture daily = mac();
        Assert.eq(0, daily.run("print", "--start", "scheduled", "--window", "22:00-06:00", "--config",
                daily.config.toString()), daily.all());
        Assert.contains(daily.out(), "<array>\n    <dict>\n      <key>Hour</key>\n      <integer>22</integer>\n");
        Assert.notContains(daily.out(), "Weekday");
        Assert.contains(daily.out(), "<string>daily</string>");
    }

    // ------------------------------------------------------------------ systemd

    @Test
    public void systemdOnDemandIsNotEnabled() throws Exception {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("install", "--start", "on-demand", "--config", f.config.toString()), f.all());
        Assert.eq(List.of("systemctl --user daemon-reload"), f.commands());
        String unit = Files.readString(userUnit(f, "applogger.service"), StandardCharsets.UTF_8);
        Assert.contains(unit, "# Start mode: on demand.");
        Assert.contains(unit, "Restart=on-failure");
        Assert.isFalse(Files.exists(userUnit(f, "applogger.timer")), "no timer");
        Assert.contains(f.out(), "It is not running.");
        // Installed again over a running, enabled service: it is disabled and stopped.
        Assert.eq(0, f.run("install", "--start", "on-demand", "--config", f.config.toString()), f.all());
        Assert.contains(f.joined(), "systemctl --user disable --now applogger.service");
    }

    @Test
    public void systemdScheduledWritesATimerAndRemovesItAgain() throws Exception {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("install", "--start", "scheduled", "--window", "08:00-18:00", "--days", "mon-fri",
                "--config", f.config.toString()), f.all());
        String unit = Files.readString(userUnit(f, "applogger.service"), StandardCharsets.UTF_8);
        Assert.contains(unit, " --window 08:00-18:00 --days mon-fri\n");
        Assert.contains(unit, "# Start mode: scheduled, 08:00-18:00 (mon-fri).");
        String timer = Files.readString(userUnit(f, "applogger.timer"), StandardCharsets.UTF_8);
        Assert.contains(timer, "OnCalendar=Mon,Tue,Wed,Thu,Fri *-*-* 08:00:00\n");
        Assert.contains(timer, "Persistent=true\n");
        Assert.contains(timer, "Unit=applogger.service\n");
        Assert.contains(timer, "WantedBy=timers.target\n");
        Assert.eq(List.of(
                "systemctl --user daemon-reload",
                "systemctl --user enable --now applogger.timer",
                "systemctl --user restart applogger.timer",
                "systemctl --user enable --now applogger.service"), f.commands());

        // 'print' shows both files.
        Assert.eq(0, f.run("print", "--window", "08:00-18:00", "--config", f.config.toString()), f.all());
        Assert.contains(f.out(), "OnCalendar=*-*-* 08:00:00\n");
        Assert.contains(f.out(), "applogger.timer ----\n");

        // Status says it is scheduled.
        f.runner.on("is-active", 3, "inactive\n");
        f.runner.on("is-enabled", 0, "enabled\n");
        Assert.eq(3, f.run("status"), f.all());
        Assert.contains(f.out(), "scheduled by applogger.timer");

        // Back to always: the timer is disabled and deleted.
        Assert.eq(0, f.run("install", "--config", f.config.toString()), f.all());
        Assert.contains(f.joined(), "systemctl --user disable --now applogger.timer");
        Assert.isFalse(Files.exists(userUnit(f, "applogger.timer")), "timer removed");
        Assert.notContains(Files.readString(userUnit(f, "applogger.service"), StandardCharsets.UTF_8), "--window");
    }

    @Test
    public void systemdUninstallRemovesTheTimer() throws Exception {
        Fixture f = new Fixture(Platform.OS.LINUX);
        Assert.eq(0, f.run("install", "--window", "08:00-18:00", "--config", f.config.toString()), f.all());
        Assert.eq(0, f.run("uninstall"), f.all());
        Assert.isFalse(Files.exists(userUnit(f, "applogger.timer")), "timer removed");
        Assert.isFalse(Files.exists(userUnit(f, "applogger.service")), "unit removed");
        Assert.contains(f.joined(), "systemctl --user disable --now applogger.timer");
    }

    // ------------------------------------------------------------------ Windows

    @Test
    public void windowsTaskOnDemandHasNoTriggerAndIsNotRun() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(0, f.run("print", "--start", "on-demand", "--config", f.config.toString()), f.all());
        Assert.notContains(f.out(), "<Triggers>");
        Assert.notContains(f.out(), "Trigger>");
        Assert.contains(f.out(), "<AllowStartOnDemand>true</AllowStartOnDemand>");
        Assert.contains(f.out(), "  </RegistrationInfo>\n  <Principals>\n");

        Fixture i = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(0, i.run("install", "--start", "on-demand", "--config", i.config.toString()), i.all());
        Assert.contains(i.joined(), "schtasks /Create /TN \\AppLogger\\applogger /XML ");
        Assert.notContains(i.joined(), "/Run");
        Assert.contains(i.out(), "It is not running.");
    }

    @Test
    public void windowsTaskScheduledGetsAWeeklyTrigger() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        Assert.eq(0, f.run("print", "--window", "07:15-19:00", "--days", "mon-wed", "--config", f.config.toString()),
                f.all());
        Assert.contains(f.out(), "    <LogonTrigger>\n");
        Assert.contains(f.out(), "    <CalendarTrigger>\n      <StartBoundary>2026-01-01T07:15:00</StartBoundary>\n"
                + "      <Enabled>true</Enabled>\n      <ScheduleByWeek>\n        <DaysOfWeek>\n"
                + "          <Monday />\n          <Tuesday />\n          <Wednesday />\n        </DaysOfWeek>\n"
                + "        <WeeksInterval>1</WeeksInterval>\n      </ScheduleByWeek>\n    </CalendarTrigger>\n");
        Assert.contains(f.out(), " --window 07:15-19:00 --days mon-wed</Arguments>");
    }

    @Test
    public void windowsSystemScheduledUsesTaskSchedulerAndReplacesTheNativeService() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.ctx.nativeSupported = true;
        f.runner.on("whoami /groups", 0, ELEVATED);
        f.runner.on("(Get-Service -Name 'AppLogger'", 0, "Running\n");
        Assert.eq(0, f.run("install", "--scope", "system", "--window", "08:00-18:00", "--config", f.config.toString()),
                f.all());
        Assert.contains(f.out(), "Task Scheduler");
        Assert.contains(f.out(), "Removed the existing ");
        Assert.contains(f.joined(), "sc.exe\" delete $name");
        Assert.contains(f.joined(), "schtasks /Create /TN \\AppLogger\\applogger /XML ");
        Assert.notContains(f.joined(), "New-Service");

        Fixture n = new Fixture(Platform.OS.WINDOWS);
        n.ctx.nativeSupported = true;
        Assert.eq(2, n.run("install", "--scope", "system", "--mode", "native", "--window", "08:00-18:00",
                "--config", n.config.toString()));
        Assert.contains(n.err(), "--start scheduled cannot be combined with --mode native");
    }

    @Test
    public void windowsNativeOnDemandIsManualAndNotStarted() {
        Fixture f = new Fixture(Platform.OS.WINDOWS);
        f.ctx.nativeSupported = true;
        f.runner.on("whoami /groups", 0, ELEVATED);
        Assert.eq(0, f.run("install", "--scope", "system", "--start", "on-demand", "--config", f.config.toString()),
                f.all());
        Assert.contains(f.joined(), "-StartupType Manual | Out-Null");
        Assert.notContains(f.joined(), "Start-Service -Name $name");
        Assert.contains(f.out(), "Starts:     on demand: only when you start it, until it is stopped or the machine"
                + " restarts (not at boot)");
    }

    @Test
    public void dryRunShowsWhenItStarts() {
        Fixture f = mac();
        Assert.eq(0, f.run("install", "--dry-run", "--window", "08:00-18:00", "--days", "mon-fri",
                "--config", f.config.toString()), f.all());
        Assert.contains(f.out(), "Starts:     scheduled: runs 08:00-18:00 (mon-fri), local time");
        Assert.isFalse(Files.exists(agent(f)), "nothing written");
    }
}
