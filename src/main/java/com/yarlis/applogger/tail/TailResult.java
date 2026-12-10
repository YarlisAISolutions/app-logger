/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import java.util.List;

/**
 * The outcome of one {@link TailReader} call.
 *
 * @param lines     the lines, oldest first
 * @param truncated the scan limit was hit before the requested number of lines was found
 * @param size      file size captured when the file was opened
 */
public record TailResult(List<String> lines, boolean truncated, long size) {

    public TailResult {
        lines = List.copyOf(lines);
    }
}
