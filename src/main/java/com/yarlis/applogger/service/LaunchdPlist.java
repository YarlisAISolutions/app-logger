/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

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
        sb.append("  <true/>\n");
        key(sb, "KeepAlive");
        sb.append("  <true/>\n");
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

    private static void key(StringBuilder sb, String key) {
        sb.append("  <key>").append(Text.xml(key)).append("</key>\n");
    }

    private static void string(StringBuilder sb, String indent, String value) {
        sb.append(indent).append("<string>").append(Text.xml(value)).append("</string>\n");
    }
}
