/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.tail.Glob;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Pattern;

/**
 * One {@code [source:<name>]} section with every value resolved (defaults applied).
 *
 * @param name          unique, case-sensitive source name
 * @param label         display name
 * @param path          the configured path or glob, after variable and {@code ~} expansion
 * @param baseDir       directory that relative paths resolve against (the config file's directory)
 * @param include       keep only lines where this regex finds a match, or {@code null}
 * @param exclude       drop lines where this regex finds a match, or {@code null}
 * @param followSymlinks tail the file even when it is a symbolic link (default {@code false}: refused)
 */
public record SourceConfig(String name, String label, String path, Path baseDir, int lines, Duration interval,
                           Charset charset, int maxLineLength, long maxScanBytes, Match match, int maxFiles,
                           Pattern include, Pattern exclude, boolean followSymlinks) {

    /** Allowed source names. */
    public static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    public SourceConfig {
        if (name == null || path == null || baseDir == null || interval == null || charset == null || match == null) {
            throw new IllegalArgumentException("incomplete source definition");
        }
        if (label == null || label.isBlank()) {
            label = name;
        }
    }

    /** Without {@code follow-symlinks} (it defaults to {@code false}). */
    public SourceConfig(String name, String label, String path, Path baseDir, int lines, Duration interval,
                        Charset charset, int maxLineLength, long maxScanBytes, Match match, int maxFiles,
                        Pattern include, Pattern exclude) {
        this(name, label, path, baseDir, lines, interval, charset, maxLineLength, maxScanBytes, match, maxFiles,
                include, exclude, false);
    }

    /** A source with every value taken from {@code defaults}. */
    public static SourceConfig of(String name, String path, Path baseDir, Defaults defaults) {
        return new SourceConfig(name, name, path, baseDir, defaults.lines(), defaults.interval(), defaults.charset(),
                defaults.maxLineLength(), defaults.maxScanBytes(), defaults.match(), defaults.maxFiles(), null, null,
                defaults.followSymlinks());
    }

    /** True when {@link #path()} contains a glob character. */
    public boolean isGlob() {
        return Glob.isGlob(path);
    }

    /** The same source with a different line count. */
    public SourceConfig withLines(int newLines) {
        return new SourceConfig(name, label, path, baseDir, newLines, interval, charset, maxLineLength,
                maxScanBytes, match, maxFiles, include, exclude, followSymlinks);
    }
}
