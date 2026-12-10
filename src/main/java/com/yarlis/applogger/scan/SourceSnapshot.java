/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.scan;

import java.time.Instant;
import java.util.List;

/**
 * The published result of the latest scan of one source. Immutable; HTTP handlers
 * only ever read these.
 *
 * @param name           source name
 * @param label          display name
 * @param path           configured path or glob
 * @param status         pending, ok, missing or error
 * @param error          message for {@code error}, otherwise {@code null}
 * @param scannedAt      when the scan started, {@code null} while pending
 * @param nextScanAt     when the next scheduled scan is due, or {@code null}
 * @param scanDurationMs how long the scan took
 * @param intervalMs     scan period
 * @param linesRequested configured line count
 * @param files          one entry per file read, newest file first
 */
public record SourceSnapshot(String name, String label, String path, Status status, String error,
                             Instant scannedAt, Instant nextScanAt, long scanDurationMs, long intervalMs,
                             int linesRequested, List<FileSnapshot> files) {

    public SourceSnapshot {
        files = files == null ? List.of() : List.copyOf(files);
    }

    public int fileCount() {
        return files.size();
    }

    /** Total lines over all files. */
    public int lineCount() {
        int total = 0;
        for (FileSnapshot file : files) {
            total += file.lineCount();
        }
        return total;
    }

    public SourceSnapshot withNextScanAt(Instant next) {
        return new SourceSnapshot(name, label, path, status, error, scannedAt, next, scanDurationMs, intervalMs,
                linesRequested, files);
    }

    public SourceSnapshot withFiles(List<FileSnapshot> newFiles, int requested) {
        return new SourceSnapshot(name, label, path, status, error, scannedAt, nextScanAt, scanDurationMs,
                intervalMs, requested, newFiles);
    }
}
