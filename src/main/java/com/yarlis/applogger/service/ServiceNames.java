/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.regex.Pattern;

/** Service names and the per-OS identifiers derived from them. */
public final class ServiceNames {

    /** Default service name. */
    public static final String DEFAULT = "applogger";

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    private static final String LAUNCHD_BASE = "com.yarlis.applogger";
    private static final String WINDOWS_BASE = "AppLogger";

    private ServiceNames() {
    }

    public static boolean isValid(String name) {
        return name != null && VALID.matcher(name).matches();
    }

    /** Returns {@code name} or throws a usage error explaining the rule. */
    public static String validate(String name) throws ServiceException {
        if (!isValid(name)) {
            throw ServiceException.usage("Invalid service name '" + name + "': use 1-32 characters"
                    + " from A-Z a-z 0-9 . _ - starting with a letter or digit (default: " + DEFAULT + ").");
        }
        return name;
    }

    public static boolean isDefault(String name) {
        return DEFAULT.equals(name);
    }

    /** systemd unit file name: {@code <name>.service}. */
    public static String systemdUnit(String name) {
        return name + ".service";
    }

    /** systemd timer file name of a scheduled service: {@code <name>.timer}. */
    public static String systemdTimer(String name) {
        return name + ".timer";
    }

    /** launchd label: {@code com.yarlis.applogger} or {@code com.yarlis.applogger.<name>}. */
    public static String launchdLabel(String name) {
        return isDefault(name) ? LAUNCHD_BASE : LAUNCHD_BASE + "." + name;
    }

    /** Windows service name: {@code AppLogger} or {@code AppLogger-<name>}. */
    public static String windowsService(String name) {
        return isDefault(name) ? WINDOWS_BASE : WINDOWS_BASE + "-" + name;
    }

    /** Windows service display name; must be unique on the machine. */
    public static String windowsDisplayName(String name) {
        return isDefault(name) ? "App Logger" : "App Logger (" + name + ")";
    }

    /** Task Scheduler folder: {@code \AppLogger\}. */
    public static String taskFolder() {
        return "\\" + WINDOWS_BASE + "\\";
    }

    /** Full Task Scheduler task name: {@code \AppLogger\<name>}. */
    public static String task(String name) {
        return taskFolder() + name;
    }
}
