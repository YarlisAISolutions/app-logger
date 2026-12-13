/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.RunWindow;

import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.Locale;

/**
 * Renders the systemd timer that starts a scheduled App Logger service at the
 * beginning of its run window. Pure: no I/O.
 */
public final class SystemdTimer {

    private SystemdTimer() {
    }

    /** The complete timer unit text ({@code \n} line endings); the spec must be scheduled. */
    public static String render(ServiceSpec spec) {
        RunWindow window = spec.window();
        if (window == null) {
            throw new IllegalArgumentException("only a scheduled service has a timer");
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("# App Logger run window ").append(window.describe())
                .append(", written by 'applogger service install'.\n\n");
        sb.append("[Unit]\n");
        sb.append("Description=").append(SystemdUnit.specifiers(spec.description())).append(" (start of the run window)\n");
        sb.append("Documentation=").append(SystemdUnit.DOCUMENTATION).append('\n');
        sb.append('\n');
        sb.append("[Timer]\n");
        sb.append("OnCalendar=").append(onCalendar(window)).append('\n');
        // A start missed while the machine was off is made up for at the next boot;
        // outside the window the service then exits at once.
        sb.append("Persistent=true\n");
        sb.append("AccuracySec=1s\n");
        sb.append("Unit=").append(ServiceNames.systemdUnit(spec.name())).append('\n');
        sb.append('\n');
        sb.append("[Install]\n");
        sb.append("WantedBy=timers.target\n");
        return sb.toString();
    }

    /** E.g. {@code Mon,Tue,Wed,Thu,Fri *-*-* 08:00:00}, or {@code *-*-* 08:00:00} for every day. */
    static String onCalendar(RunWindow window) {
        StringBuilder sb = new StringBuilder();
        if (!window.everyDay()) {
            for (DayOfWeek day : window.days()) {
                sb.append(sb.length() == 0 ? "" : ",").append(day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH));
            }
            sb.append(' ');
        }
        sb.append(String.format(Locale.ROOT, "*-*-* %02d:%02d:00", window.start().getHour(), window.start().getMinute()));
        return sb.toString();
    }
}
