/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.testkit;

import java.util.Objects;

/** Minimal assertions. Every failure throws {@link AssertionError} with a readable message. */
public final class Assert {

    /** A block of code that may throw. */
    @FunctionalInterface
    public interface ThrowingRunnable {
        void run() throws Throwable;
    }

    private Assert() {
    }

    public static void fail(String message) {
        throw new AssertionError(message);
    }

    public static void isTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void isFalse(boolean condition, String message) {
        if (condition) {
            throw new AssertionError(message);
        }
    }

    public static void notNull(Object value, String message) {
        if (value == null) {
            throw new AssertionError(message + " (was null)");
        }
    }

    public static void isNull(Object value, String message) {
        if (value != null) {
            throw new AssertionError(message + " (expected null but was <" + value + ">)");
        }
    }

    /** Equality by {@link Objects#equals}. Expected value first. */
    public static void eq(Object expected, Object actual) {
        eq(expected, actual, null);
    }

    public static void eq(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError((message == null ? "" : message + ": ")
                    + "expected <" + show(expected) + "> but was <" + show(actual) + ">");
        }
    }

    public static void eq(long expected, long actual) {
        if (expected != actual) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }

    public static void eq(long expected, long actual, String message) {
        if (expected != actual) {
            throw new AssertionError(message + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    public static void contains(String haystack, String needle) {
        if (haystack == null || !haystack.contains(needle)) {
            throw new AssertionError("expected text containing <" + needle + "> but was <" + show(haystack) + ">");
        }
    }

    public static void notContains(String haystack, String needle) {
        if (haystack != null && haystack.contains(needle)) {
            throw new AssertionError("expected text NOT containing <" + needle + "> but was <" + show(haystack) + ">");
        }
    }

    /**
     * Runs {@code code} and requires it to throw an instance of {@code type}.
     *
     * @return the thrown exception, for further assertions
     */
    public static <T extends Throwable> T throwsType(Class<T> type, ThrowingRunnable code) {
        try {
            code.run();
        } catch (Throwable thrown) {
            if (type.isInstance(thrown)) {
                return type.cast(thrown);
            }
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + thrown, thrown);
        }
        throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
    }

    private static String show(Object value) {
        String text = String.valueOf(value);
        return text.length() > 600 ? text.substring(0, 600) + "…(" + text.length() + " chars)" : text;
    }
}
