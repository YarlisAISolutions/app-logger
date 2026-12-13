/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.Locale;

/** When an installed service runs ({@code service install --start ...}). */
public enum StartMode {

    /** Starts at boot or login, is started by install, and is restarted when it stops. */
    ALWAYS("always"),
    /** Registered only: runs when someone starts it, until it is stopped or the machine restarts. */
    ON_DEMAND("on-demand"),
    /** Runs inside a daily time window on chosen weekdays and exits when the window ends. */
    SCHEDULED("scheduled");

    private final String id;

    StartMode(String id) {
        this.id = id;
    }

    /** The value used on the command line. */
    public String id() {
        return id;
    }

    /** @return the mode, or {@code null} when {@code text} is not one */
    public static StartMode parse(String text) {
        switch (text == null ? "" : text.trim().toLowerCase(Locale.ROOT)) {
            case "always":
            case "auto":
                return ALWAYS;
            case "on-demand":
            case "ondemand":
            case "manual":
                return ON_DEMAND;
            case "scheduled":
            case "schedule":
                return SCHEDULED;
            default:
                return null;
        }
    }
}
