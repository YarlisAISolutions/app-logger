/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.RunWindow;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Renders a Task Scheduler 1.2 task definition for App Logger. Registering from
 * XML (instead of {@code schtasks /TR}) is what allows an unlimited execution time,
 * restart-on-failure and command lines longer than 261 characters. Pure: no I/O.
 */
public final class WindowsTaskXml {

    /** Well-known SID of the LocalSystem account. */
    public static final String SYSTEM_SID = "S-1-5-18";

    private WindowsTaskXml() {
    }

    /**
     * @param spec   the service definition
     * @param userId {@code DOMAIN\\user} for user scope (ignored for system scope)
     */
    public static String render(ServiceSpec spec, String userId) {
        boolean system = spec.scope() == Scope.SYSTEM;
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n");
        sb.append("<Task version=\"1.2\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\">\n");
        sb.append("  <RegistrationInfo>\n");
        sb.append("    <Description>").append(Text.xml(spec.description())).append("</Description>\n");
        sb.append("    <URI>").append(Text.xml(ServiceNames.task(spec.name()))).append("</URI>\n");
        sb.append("  </RegistrationInfo>\n");
        if (spec.startMode() != StartMode.ON_DEMAND) {
            // On demand: no trigger at all, so only 'service start' (schtasks /Run) runs it.
            sb.append("  <Triggers>\n");
            if (system) {
                sb.append("    <BootTrigger>\n");
                sb.append("      <Enabled>true</Enabled>\n");
                sb.append("    </BootTrigger>\n");
            } else {
                sb.append("    <LogonTrigger>\n");
                sb.append("      <Enabled>true</Enabled>\n");
                sb.append("      <UserId>").append(Text.xml(userId)).append("</UserId>\n");
                sb.append("    </LogonTrigger>\n");
            }
            if (spec.window() != null) {
                calendarTrigger(sb, spec.window());
            }
            sb.append("  </Triggers>\n");
        }
        sb.append("  <Principals>\n");
        sb.append("    <Principal id=\"Author\">\n");
        if (system) {
            sb.append("      <UserId>").append(SYSTEM_SID).append("</UserId>\n");
            sb.append("      <RunLevel>HighestAvailable</RunLevel>\n");
        } else {
            sb.append("      <UserId>").append(Text.xml(userId)).append("</UserId>\n");
            sb.append("      <LogonType>InteractiveToken</LogonType>\n");
            sb.append("      <RunLevel>LeastPrivilege</RunLevel>\n");
        }
        sb.append("    </Principal>\n");
        sb.append("  </Principals>\n");
        sb.append("  <Settings>\n");
        sb.append("    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>\n");
        sb.append("    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>\n");
        sb.append("    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>\n");
        sb.append("    <AllowHardTerminate>true</AllowHardTerminate>\n");
        sb.append("    <StartWhenAvailable>true</StartWhenAvailable>\n");
        sb.append("    <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>\n");
        sb.append("    <IdleSettings>\n");
        sb.append("      <StopOnIdleEnd>false</StopOnIdleEnd>\n");
        sb.append("      <RestartOnIdle>false</RestartOnIdle>\n");
        sb.append("    </IdleSettings>\n");
        sb.append("    <AllowStartOnDemand>true</AllowStartOnDemand>\n");
        sb.append("    <Enabled>true</Enabled>\n");
        sb.append("    <Hidden>false</Hidden>\n");
        sb.append("    <RunOnlyIfIdle>false</RunOnlyIfIdle>\n");
        sb.append("    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>\n");
        sb.append("    <Priority>7</Priority>\n");
        sb.append("    <RestartOnFailure>\n");
        sb.append("      <Interval>PT1M</Interval>\n");
        sb.append("      <Count>999</Count>\n");
        sb.append("    </RestartOnFailure>\n");
        sb.append("  </Settings>\n");
        sb.append("  <Actions Context=\"Author\">\n");
        sb.append("    <Exec>\n");
        sb.append("      <Command>").append(Text.xml(Text.windowsPath(system ? spec.java() : spec.javaw())))
                .append("</Command>\n");
        sb.append("      <Arguments>").append(Text.xml(arguments(spec))).append("</Arguments>\n");
        sb.append("      <WorkingDirectory>").append(Text.xml(Text.windowsPath(spec.workingDir())))
                .append("</WorkingDirectory>\n");
        sb.append("    </Exec>\n");
        sb.append("  </Actions>\n");
        sb.append("</Task>\n");
        return sb.toString();
    }

    /**
     * Everything after the executable, with every path double-quoted; system scope
     * adds {@code -Xrs}.
     */
    public static String arguments(ServiceSpec spec) {
        List<String> args = new ArrayList<>();
        for (String jvmArg : spec.jvmArgs()) {
            args.add(Text.win(jvmArg, false));
        }
        if (spec.scope() == Scope.SYSTEM) {
            args.add("-Xrs");   // session 0: survive interactive users logging off
        }
        args.add("-jar");
        args.add(Text.win(Text.windowsPath(spec.appJar()), true));
        args.add("run");
        args.add("--config");
        args.add(Text.win(Text.windowsPath(spec.configFile()), true));
        if (spec.logFile() != null) {
            args.add("--log-file");
            args.add(Text.win(Text.windowsPath(spec.logFile()), true));
        }
        for (String arg : spec.windowArguments()) {
            args.add(Text.win(arg, false));
        }
        return Text.joinWin(args);
    }

    /**
     * Starts the task at the beginning of the run window on each chosen weekday. The
     * start boundary only fixes the time of day (local time); its date is in the past.
     */
    private static void calendarTrigger(StringBuilder sb, RunWindow window) {
        sb.append("    <CalendarTrigger>\n");
        sb.append("      <StartBoundary>").append(String.format(Locale.ROOT, "2026-01-01T%02d:%02d:00",
                window.start().getHour(), window.start().getMinute())).append("</StartBoundary>\n");
        sb.append("      <Enabled>true</Enabled>\n");
        sb.append("      <ScheduleByWeek>\n");
        sb.append("        <DaysOfWeek>\n");
        for (DayOfWeek day : window.days()) {
            String name = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH);   // <Monday />
            sb.append("          <").append(name).append(" />\n");
        }
        sb.append("        </DaysOfWeek>\n");
        sb.append("        <WeeksInterval>1</WeeksInterval>\n");
        sb.append("      </ScheduleByWeek>\n");
        sb.append("    </CalendarTrigger>\n");
    }

    /** The bytes Task Scheduler expects for a {@code UTF-16} declaration: UTF-16LE with a BOM. */
    public static byte[] encode(String xml) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(xml.length() * 2 + 2);
        bytes.write(0xFF);
        bytes.write(0xFE);
        byte[] body = xml.replace("\r\n", "\n").replace("\n", "\r\n").getBytes(StandardCharsets.UTF_16LE);
        bytes.write(body, 0, body.length);
        return bytes.toByteArray();
    }
}
