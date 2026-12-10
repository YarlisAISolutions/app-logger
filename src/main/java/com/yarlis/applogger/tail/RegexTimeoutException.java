/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

/**
 * A source's {@code include}/{@code exclude} regex used up its matching budget on a
 * file (catastrophic backtracking), or overflowed the regex engine's stack.
 */
public final class RegexTimeoutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The message shown on the source. */
    public static final String MESSAGE = "include/exclude took too long on a line;"
            + " simplify the pattern (avoid several .* and nested repetition)";

    public RegexTimeoutException() {
        super(MESSAGE, null, false, false);
    }
}
