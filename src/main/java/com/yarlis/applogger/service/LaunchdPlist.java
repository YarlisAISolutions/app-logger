/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.RunWindow;

import java.time.DayOfWeek;

/**
 * Renders a launchd property list (LaunchAgent or LaunchDaemon) for App Logger.
 * Pure: no I/O. Every value is XML-escaped.
 */
public final class LaunchdPlist {

    private LaunchdPlist() {
    }

    /**
     * The complete plist text. {@link ServiceSpec#logFile()} receives the process's
     * standard output and error (App Logger logs to stderr), so {@code --log-file} is
     * not passed and lines are not written twice.
     */
    public static String render(ServiceSpec spec) {
        StringBuilder sb = new StringBuilder(1536);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\""
                + " \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n");
        sb.append("<plist version=\"1.0\">\n");
        sb.append("<dict>\n");
        key(sb, "Label");
        string(sb, "  ", ServiceNames.launchdLabel(spec.name()));
        key(sb, "ProgramArguments");
        sb.append("  <array>\n");
        for (String arg : spec.commandLine(Text::unixPath, false)) {
            string(sb, "    ", arg);
        }
        sb.append("  </array>\n");
        key(sb, "RunAtLoad");
        sb.append(spec.startMode() == StartMode.ON_DEMAND ? "  <false/>\n" : "  <true/>\n");
        key(sb, "KeepAlive");
        switch (spec.startMode()) {
            case ON_DEMAND:
                // Restart after a crash (a fatal signal) only. Not SuccessfulExit: launchd
                // documents that key as implying RunAtLoad, which would start the job at
                // every login.
                keepAlive(sb, "Crashed", true);
                break;
            case SCHEDULED:
                // Restart after a failure, but not after exit code 0: that is how the
                // process ends when its window is over.
                keepAlive(sb, "SuccessfulExit", false);
                break;
            default:
                sb.append("  <true/>\n");
                break;
        }
        if (spec.window() != null) {
            key(sb, "StartCalendarInterval");
            calendar(sb, spec.window());
        }
        key(sb, "ProcessType");
        string(sb, "  ", "Background");
        key(sb, "ThrottleInterval");
        sb.append("  <integer>10</integer>\n");
        key(sb, "WorkingDirectory");
        string(sb, "  ", Text.unixPath(spec.workingDir()));
        if (spec.runAsUser() != null) {
            key(sb, "UserName");
            string(sb, "  ", spec.runAsUser());
        }
        if (spec.runAsGroup() != null) {
            key(sb, "GroupName");
            string(sb, "  ", spec.runAsGroup());
        }
        if (spec.logFile() != null) {
            key(sb, "StandardOutPath");
            string(sb, "  ", Text.unixPath(spec.logFile()));
            key(sb, "StandardErrorPath");
            string(sb, "  ", Text.unixPath(spec.logFile()));
        }
        sb.append("</dict>\n");
        sb.append("</plist>\n");
        return sb.toString();
    }

    /** One start per chosen weekday; launchd counts Sunday as 0. */
    private static void calendar(StringBuilder sb, RunWindow window) {
        sb.append("  <array>\n");
        if (window.everyDay()) {
            calendarEntry(sb, window, -1);
        } else {
            for (DayOfWeek day : window.days()) {
                calendarEntry(sb, window, day.getValue() % 7);
            }
        }
        sb.append("  </array>\n");
    }

    private static void calendarEntry(StringBuilder sb, RunWindow window, int weekday) {
        sb.append("    <dict>\n");
        if (weekday >= 0) {
            sb.append("      <key>Weekday</key>\n      <integer>").append(weekday).append("</integer>\n");
        }
        sb.append("      <key>Hour</key>\n      <integer>").append(window.start().getHour()).append("</integer>\n");
        sb.append("      <key>Minute</key>\n      <integer>").append(window.start().getMinute())
                .append("</integer>\n");
        sb.append("    </dict>\n");
    }

    private static void keepAlive(StringBuilder sb, String condition, boolean value) {
        sb.append("  <dict>\n");
        sb.append("    <key>").append(condition).append("</key>\n");
        sb.append("    <").append(value).append("/>\n");
        sb.append("  </dict>\n");
    }

    private static void key(StringBuilder sb, String key) {
        sb.append("  <key>").append(Text.xml(key)).append("</key>\n");
    }

    private static void string(StringBuilder sb, String indent, String value) {
        sb.append(indent).append("<string>").append(Text.xml(value)).append("</string>\n");
    }
}
