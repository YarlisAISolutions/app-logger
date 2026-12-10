/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

/**
 * Makes log text safe to print on a terminal: C0 control characters except TAB
 * (U+0000-U+001F), DEL (U+007F) and C1 controls (U+0080-U+009F) become U+FFFD, so log
 * content cannot inject escape sequences (cursor movement, title changes, hyperlinks...).
 */
public final class ControlChars {

    /** The replacement character. */
    public static final char REPLACEMENT = '�';

    private ControlChars() {
    }

    /** True for the characters {@link #replace(String)} replaces. */
    public static boolean isUnsafe(char c) {
        return (c < 0x20 && c != '\t') || (c >= 0x7F && c <= 0x9F);
    }

    /** {@code text} with every unsafe control character replaced by U+FFFD; the same instance when there is none. */
    public static String replace(String text) {
        if (text == null) {
            return null;
        }
        int i = 0;
        while (i < text.length() && !isUnsafe(text.charAt(i))) {
            i++;
        }
        if (i == text.length()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        sb.append(text, 0, i);
        for (; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append(isUnsafe(c) ? REPLACEMENT : c);
        }
        return sb.toString();
    }
}
