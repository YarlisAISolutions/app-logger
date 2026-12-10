/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

import com.yarlis.applogger.scan.FileSnapshot;
import com.yarlis.applogger.scan.SourceSnapshot;
import com.yarlis.applogger.util.ControlChars;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** JSON and text renderings of snapshots, plus the {@code q} / {@code lines} filters. */
public final class SourceViews {

    private SourceViews() {
    }

    /** Summary object as listed by {@code /api/v1/sources}. */
    public static Map<String, Object> summary(SourceSnapshot s) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", s.name());
        map.put("label", s.label());
        map.put("path", s.path());
        map.put("status", s.status().id());
        map.put("error", s.error());
        map.put("scannedAt", s.scannedAt() == null ? null : s.scannedAt().toString());
        map.put("nextScanAt", s.nextScanAt() == null ? null : s.nextScanAt().toString());
        map.put("scanDurationMs", s.scanDurationMs());
        map.put("intervalMs", s.intervalMs());
        map.put("linesRequested", s.linesRequested());
        map.put("fileCount", s.fileCount());
        map.put("lineCount", s.lineCount());
        return map;
    }

    /** Full snapshot: the summary plus {@code files}. */
    public static Map<String, Object> full(SourceSnapshot s) {
        Map<String, Object> map = summary(s);
        List<Object> files = new ArrayList<>();
        for (FileSnapshot f : s.files()) {
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("file", f.file());
            file.put("size", f.size() < 0 ? null : f.size());
            file.put("modifiedAt", f.modifiedAt() == null ? null : f.modifiedAt().toString());
            file.put("lineCount", f.lineCount());
            file.put("truncated", f.truncated());
            file.put("error", f.error());
            file.put("lines", f.lines());
            files.add(file);
        }
        map.put("files", files);
        return map;
    }

    /**
     * Applies the {@code q} filter (case-insensitive substring) and then keeps the
     * last {@code lines} lines of each file.
     *
     * @param q     filter text or {@code null}
     * @param lines line limit or {@code null}
     */
    public static SourceSnapshot filter(SourceSnapshot s, String q, Integer lines) {
        if ((q == null || q.isEmpty()) && lines == null) {
            return s;
        }
        String needle = q == null || q.isEmpty() ? null : q.toLowerCase(Locale.ROOT);
        List<FileSnapshot> files = new ArrayList<>(s.files().size());
        for (FileSnapshot f : s.files()) {
            List<String> kept = new ArrayList<>();
            for (String line : f.lines()) {
                if (needle == null || line.toLowerCase(Locale.ROOT).contains(needle)) {
                    kept.add(line);
                }
            }
            if (lines != null && kept.size() > lines) {
                kept = kept.subList(kept.size() - lines, kept.size());
            }
            files.add(f.withLines(kept));
        }
        return s.withFiles(files, lines == null ? s.linesRequested() : lines);
    }

    /**
     * Plain-text rendering: lines joined with {@code \n}, trailing {@code \n}. With
     * more than one file every block is preceded by {@code ==> file <==} and blocks
     * are separated by a blank line, like {@code tail}. Control characters (other than
     * TAB) in lines, file names and messages are replaced with U+FFFD so the text cannot
     * carry terminal escape sequences.
     */
    public static String text(SourceSnapshot s) {
        StringBuilder sb = new StringBuilder();
        boolean headers = s.files().size() > 1;
        boolean first = true;
        for (FileSnapshot f : s.files()) {
            if (headers) {
                if (!first) {
                    sb.append('\n');
                }
                sb.append("==> ").append(ControlChars.replace(f.file())).append(" <==\n");
            }
            first = false;
            if (f.error() != null) {
                sb.append("[error: ").append(ControlChars.replace(f.error())).append("]\n");
            }
            for (String line : f.lines()) {
                sb.append(ControlChars.replace(line)).append('\n');
            }
        }
        return sb.toString();
    }
}
