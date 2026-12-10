/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import java.util.Locale;

/** What to tail when a glob matches several files. */
public enum Match {
    /** Only the most recently modified match. */
    NEWEST,
    /** The {@code max-files} newest matches, newest first. */
    ALL;

    /** Parses {@code newest} / {@code all}, case-insensitively. */
    public static Match parse(String text) {
        String value = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        switch (value) {
            case "newest":
                return NEWEST;
            case "all":
                return ALL;
            default:
                throw new IllegalArgumentException("must be 'newest' or 'all' (was '" + text + "')");
        }
    }

    /** The configuration spelling, {@code newest} or {@code all}. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
