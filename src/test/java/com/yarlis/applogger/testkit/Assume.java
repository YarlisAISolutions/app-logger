/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.testkit;

/** Conditional execution: a failed assumption skips the test instead of failing it. */
public final class Assume {

    /** Thrown to mark a test as skipped. */
    public static final class SkipException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public SkipException(String reason) {
            super(reason);
        }
    }

    private Assume() {
    }

    /** Skips the current test unless {@code condition} holds. */
    public static void that(boolean condition, String reason) {
        if (!condition) {
            throw new SkipException(reason);
        }
    }

    /** Unconditionally skips the current test. */
    public static void skip(String reason) {
        throw new SkipException(reason);
    }
}
