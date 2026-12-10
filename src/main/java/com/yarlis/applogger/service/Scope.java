/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.Locale;

/** Who a background service belongs to: the current user, or the whole machine. */
public enum Scope {
    USER, SYSTEM;

    /** Lower-case name as typed on the command line. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses {@code user} / {@code system} case-insensitively; {@code null} when unknown. */
    public static Scope parse(String text) {
        if (text == null) {
            return null;
        }
        switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "user":
                return USER;
            case "system":
                return SYSTEM;
            default:
                return null;
        }
    }
}
