/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * What {@link TailReader} should read.
 *
 * @param lines         how many lines to return (after filtering)
 * @param charset       file charset
 * @param maxLineLength longer lines are cut to this many characters, the last being {@code …}
 * @param maxScanBytes  stop after reading this many bytes back from the end
 * @param include       keep only lines where this regex finds a match, or {@code null}
 * @param exclude       drop lines where this regex finds a match, or {@code null}
 */
public record TailOptions(int lines, Charset charset, int maxLineLength, long maxScanBytes,
                          Pattern include, Pattern exclude) {

    public TailOptions {
        if (lines < 1) {
            throw new IllegalArgumentException("lines must be at least 1");
        }
        if (maxLineLength < 2) {
            throw new IllegalArgumentException("maxLineLength must be at least 2");
        }
        if (maxScanBytes < 1) {
            throw new IllegalArgumentException("maxScanBytes must be positive");
        }
        if (charset == null) {
            charset = StandardCharsets.UTF_8;
        }
    }

    /** UTF-8, 8192-character lines, 16 MB scan limit, no filters. */
    public static TailOptions of(int lines) {
        return new TailOptions(lines, StandardCharsets.UTF_8, 8192, 16L * 1024 * 1024, null, null);
    }

    /** True when {@code line} passes {@code include}/{@code exclude}. */
    public boolean accepts(String line) {
        if (include != null && !include.matcher(line).find()) {
            return false;
        }
        return exclude == null || !exclude.matcher(line).find();
    }
}
