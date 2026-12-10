/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parsing and formatting of the scalar value types used in the configuration:
 * durations, sizes, booleans and bounded integers. Every parse method throws
 * {@link IllegalArgumentException} with a message suitable for a config error.
 */
public final class Values {

    /** Shortest allowed scan interval. */
    public static final Duration MIN_INTERVAL = Duration.ofMillis(200);
    /** Longest allowed scan interval. */
    public static final Duration MAX_INTERVAL = Duration.ofHours(24);

    private static final Pattern DURATION = Pattern.compile("(\\d{1,12})\\s*(ms|s|m|h|d)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE = Pattern.compile("(\\d{1,15})\\s*(b|kb|mb|gb)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d{1,10}");

    private Values() {
    }

    /** {@code <number><unit>} with unit {@code ms s m h d}; a bare number is seconds. */
    public static Duration parseDuration(String text) {
        Matcher m = DURATION.matcher(text == null ? "" : text.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("'" + text + "' is not a duration (use e.g. 500ms, 30s, 2m, 1h, 1d)");
        }
        long amount = Long.parseLong(m.group(1));
        String unit = m.group(2) == null ? "s" : m.group(2).toLowerCase(Locale.ROOT);
        try {
            switch (unit) {
                case "ms":
                    return Duration.ofMillis(amount);
                case "s":
                    return Duration.ofSeconds(amount);
                case "m":
                    return Duration.ofMinutes(amount);
                case "h":
                    return Duration.ofHours(amount);
                default:
                    return Duration.ofDays(amount);
            }
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("'" + text + "' is too large");
        }
    }

    /** A duration between {@link #MIN_INTERVAL} and {@link #MAX_INTERVAL}. */
    public static Duration parseInterval(String text) {
        Duration d = parseDuration(text);
        if (d.compareTo(MIN_INTERVAL) < 0 || d.compareTo(MAX_INTERVAL) > 0) {
            throw new IllegalArgumentException("'" + text + "' is out of range (200ms to 24h)");
        }
        return d;
    }

    /** {@code <number>} bytes, or with unit {@code B KB MB GB} (powers of 1024), case-insensitive. */
    public static long parseSize(String text) {
        Matcher m = SIZE.matcher(text == null ? "" : text.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("'" + text + "' is not a size (use e.g. 4096, 64KB, 16MB, 1GB)");
        }
        long amount = Long.parseLong(m.group(1));
        String unit = m.group(2) == null ? "b" : m.group(2).toLowerCase(Locale.ROOT);
        long factor = switch (unit) {
            case "kb" -> 1024L;
            case "mb" -> 1024L * 1024;
            case "gb" -> 1024L * 1024 * 1024;
            default -> 1L;
        };
        try {
            return Math.multiplyExact(amount, factor);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("'" + text + "' is too large");
        }
    }

    /** {@code true/false/yes/no/on/off/1/0}, case-insensitive. */
    public static boolean parseBool(String text) {
        String value = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        switch (value) {
            case "true":
            case "yes":
            case "on":
            case "1":
                return true;
            case "false":
            case "no":
            case "off":
            case "0":
                return false;
            default:
                throw new IllegalArgumentException("'" + text + "' is not a boolean (use true or false)");
        }
    }

    /** A whole number in {@code [min, max]}. */
    public static int parseInt(String text, int min, int max) {
        String value = text == null ? "" : text.trim();
        if (!INTEGER.matcher(value).matches()) {
            throw new IllegalArgumentException("'" + text + "' is not a whole number");
        }
        long n = Long.parseLong(value);
        if (n < min || n > max) {
            throw new IllegalArgumentException(value + " is out of range (" + min + " to " + max + ")");
        }
        return (int) n;
    }

    /**
     * Compact form of a duration in the largest single unit that represents it
     * exactly, e.g. {@code 500ms}, {@code 30s}, {@code 90m}, {@code 1d}. The result
     * is always accepted by {@link #parseDuration(String)}.
     */
    public static String formatDuration(Duration d) {
        long ms = d.toMillis();
        if (ms % 1000 != 0) {
            return ms + "ms";
        }
        long s = ms / 1000;
        if (s != 0 && s % 86400 == 0) {
            return s / 86400 + "d";
        }
        if (s != 0 && s % 3600 == 0) {
            return s / 3600 + "h";
        }
        if (s != 0 && s % 60 == 0) {
            return s / 60 + "m";
        }
        return s + "s";
    }

    /** Human form of a byte count, e.g. {@code 512 B}, {@code 1.5 KB}, {@code 16.0 MB}. */
    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, "%.1f %s", value, units[unit]);
    }
}
