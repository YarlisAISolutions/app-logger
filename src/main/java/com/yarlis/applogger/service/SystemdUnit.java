/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.List;

/** Renders a systemd unit file for App Logger. Pure: no I/O. */
public final class SystemdUnit {

    /** Project documentation link written into the unit. */
    public static final String DOCUMENTATION = "https://github.com/YarlisAISolutions/app-logger";

    private SystemdUnit() {
    }

    /** The complete unit file text ({@code \n} line endings). */
    public static String render(ServiceSpec spec) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("# App Logger service, written by 'applogger service install'.\n");
        sb.append("# Remove it with 'applogger service uninstall");
        if (spec.scope() == Scope.SYSTEM) {
            sb.append(" --scope system");
        }
        if (!ServiceNames.isDefault(spec.name())) {
            sb.append(" --name ").append(spec.name());
        }
        sb.append("'.\n");
        if (spec.startMode() == StartMode.ON_DEMAND) {
            sb.append("# Start mode: on demand. It is not enabled; start it with 'applogger service start'.\n");
        } else if (spec.startMode() == StartMode.SCHEDULED) {
            sb.append("# Start mode: scheduled, ").append(spec.window().describe())
                    .append(". It exits when the window ends; ")
                    .append(ServiceNames.systemdTimer(spec.name())).append(" starts it again.\n");
        }
        sb.append('\n');
        sb.append("[Unit]\n");
        sb.append("Description=").append(specifiers(spec.description())).append('\n');
        sb.append("Documentation=").append(DOCUMENTATION).append('\n');
        sb.append("After=network.target\n");
        sb.append('\n');
        sb.append("[Service]\n");
        sb.append("Type=simple\n");
        sb.append("ExecStart=").append(execStart(spec.commandLine(Text::unixPath, false))).append('\n');
        sb.append("WorkingDirectory=").append(specifiers(Text.unixPath(spec.workingDir()))).append('\n');
        if (spec.runAsUser() != null) {
            sb.append("User=").append(specifiers(spec.runAsUser())).append('\n');
        }
        if (spec.runAsGroup() != null) {
            sb.append("Group=").append(specifiers(spec.runAsGroup())).append('\n');
        }
        sb.append("Restart=on-failure\n");
        sb.append("RestartSec=5\n");
        // The JVM exits with 128+SIGTERM when systemd stops it: that is a clean stop.
        sb.append("SuccessExitStatus=143\n");
        sb.append("NoNewPrivileges=true\n");
        if (spec.scope() == Scope.SYSTEM) {
            // In user units sandboxing needs unprivileged user namespaces, which many
            // distributions restrict; the unit would then fail with 226/NAMESPACE.
            sb.append("ProtectSystem=full\n");
        }
        sb.append('\n');
        sb.append("[Install]\n");
        sb.append("WantedBy=").append(spec.scope() == Scope.SYSTEM ? "multi-user.target" : "default.target")
                .append('\n');
        return sb.toString();
    }

    /** Joins arguments into an {@code ExecStart=} value. */
    public static String execStart(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (String arg : args) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(quote(arg));
        }
        return sb.toString();
    }

    /**
     * Quotes one {@code ExecStart=} argument: {@code %} becomes {@code %%} (specifiers),
     * {@code $} becomes {@code $$} (variable expansion), and arguments containing
     * whitespace, quotes, backslashes or {@code ;} are wrapped in double quotes with
     * {@code \} and {@code "} escaped.
     */
    public static String quote(String arg) {
        boolean needsQuotes = arg.isEmpty();
        for (int i = 0; i < arg.length() && !needsQuotes; i++) {
            char c = arg.charAt(i);
            needsQuotes = Character.isWhitespace(c) || Character.isSpaceChar(c)
                    || c == '"' || c == '\'' || c == '\\' || c == ';';
        }
        String text = arg.replace("%", "%%").replace("$", "$$");
        if (!needsQuotes) {
            return text;
        }
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /** Escapes {@code %} for directives that expand specifiers but take the value verbatim. */
    static String specifiers(String value) {
        return value.replace("%", "%%");
    }
}
