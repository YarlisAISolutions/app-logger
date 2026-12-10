/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.util.Log;

import java.nio.file.Path;

/**
 * The {@code [log]} section: App Logger's own diagnostic log.
 *
 * @param level   minimum level
 * @param file    log file, {@code null} = stderr only
 * @param maxSize rotate when the file exceeds this many bytes
 * @param keep    rotated files kept (0–20)
 */
public record LogConfig(Log.Level level, Path file, long maxSize, int keep) {

    public static final LogConfig DEFAULT = new LogConfig(Log.Level.INFO, null, 5L * 1024 * 1024, 3);

    public LogConfig {
        if (level == null) {
            level = Log.Level.INFO;
        }
    }
}
