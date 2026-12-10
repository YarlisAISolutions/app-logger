/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.scan;

import java.time.Instant;
import java.util.List;

/**
 * The tail of one file at one point in time. Immutable.
 *
 * @param file       absolute path
 * @param size       size in bytes when read, or -1 when unknown
 * @param modifiedAt last modification time, or {@code null} when unknown
 * @param truncated  the scan limit was hit before enough lines were found
 * @param error      read error for this file, or {@code null}
 * @param lines      oldest first
 */
public record FileSnapshot(String file, long size, Instant modifiedAt, boolean truncated, String error,
                           List<String> lines) {

    public FileSnapshot {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }

    public int lineCount() {
        return lines.size();
    }

    /** The same file with different lines. */
    public FileSnapshot withLines(List<String> newLines) {
        return new FileSnapshot(file, size, modifiedAt, truncated, error, newLines);
    }
}
