/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * The {@code [defaults]} section: values every source inherits unless it overrides them.
 *
 * @param lines         last N lines per file (1–10000)
 * @param interval      scan period (200ms–24h)
 * @param charset       charset of the log files
 * @param maxLineLength characters per line before cutting (64–1048576)
 * @param maxScanBytes  bytes read from the end of one file per scan (at least 4 KB)
 * @param match         newest or all glob matches
 * @param maxFiles      newest N matches with {@code match = all} (1–50)
 * @param followSymlinks tail a file even when it (the final path component) is a symbolic link
 */
public record Defaults(int lines, Duration interval, Charset charset, int maxLineLength,
                       long maxScanBytes, Match match, int maxFiles, boolean followSymlinks) {

    /** Without {@code follow-symlinks} (it defaults to {@code false}). */
    public Defaults(int lines, Duration interval, Charset charset, int maxLineLength,
                    long maxScanBytes, Match match, int maxFiles) {
        this(lines, interval, charset, maxLineLength, maxScanBytes, match, maxFiles, false);
    }

    public static final int MIN_LINES = 1;
    public static final int MAX_LINES = 10_000;
    public static final int MIN_LINE_LENGTH = 64;
    public static final int MAX_LINE_LENGTH = 1_048_576;
    public static final long MIN_SCAN_BYTES = 4L * 1024;
    public static final long MAX_SCAN_BYTES = 1024L * 1024 * 1024;
    public static final int MIN_FILES = 1;
    public static final int MAX_FILES = 50;

    public static final Defaults DEFAULT = new Defaults(200, Duration.ofMinutes(2), StandardCharsets.UTF_8,
            8192, 16L * 1024 * 1024, Match.NEWEST, 10, false);
}
