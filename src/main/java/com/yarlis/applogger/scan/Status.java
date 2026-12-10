/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.scan;

import java.util.Locale;

/** Source status as reported by the API. */
public enum Status {
    /** Not scanned yet. */
    PENDING,
    /** Scanned successfully. */
    OK,
    /** File absent or glob has no match. */
    MISSING,
    /** I/O or permission failure. */
    ERROR;

    /** Lower-case API spelling: {@code pending}, {@code ok}, {@code missing}, {@code error}. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
