/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal JSON writer. Supports {@link Map} (keys via {@code String.valueOf}),
 * {@link Iterable}, {@code Object[]}, {@link CharSequence}, {@link Number},
 * {@link Boolean}, {@code null}; anything else (for example {@link Instant} or
 * {@link java.nio.file.Path}) is written as its {@code toString()} string.
 *
 * <p>Escaping: {@code "} and {@code \} are backslash-escaped, every control
 * character below U+0020 (and U+2028/U+2029, U+007F) is written as
 * <code>&#92;u00XX</code>, and unpaired surrogates are replaced with U+FFFD so the output
 * is always valid UTF-8 once encoded.
 */
public final class Json {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Json() {
    }

    /** Serialises {@code value} as compact JSON. */
    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder(256);
        write(sb, value, 0);
        return sb.toString();
    }

    /** {@code text} as a JSON string literal including the quotes; {@code null} → {@code null}. */
    public static String quote(CharSequence text) {
        if (text == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(text.length() + 2);
        appendQuoted(sb, text);
        return sb.toString();
    }

    /** The error body used by the HTTP API: {@code {"error":code,"message":message}}. */
    public static String error(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("error", code);
        map.put("message", message);
        return stringify(map);
    }

    /** Appends {@code text} as a quoted, escaped JSON string. */
    public static void appendQuoted(StringBuilder sb, CharSequence text) {
        sb.append('"');
        int length = text.length();
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c == '"') {
                sb.append("\\\"");
            } else if (c == '\\') {
                sb.append("\\\\");
            } else if (c < 0x20 || c == 0x7F || c == ' ' || c == ' ') {
                sb.append("\\u").append(HEX[(c >> 12) & 0xF]).append(HEX[(c >> 8) & 0xF])
                        .append(HEX[(c >> 4) & 0xF]).append(HEX[c & 0xF]);
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 < length && Character.isLowSurrogate(text.charAt(i + 1))) {
                    sb.append(c).append(text.charAt(i + 1));
                    i++;
                } else {
                    sb.append('�');
                }
            } else if (Character.isLowSurrogate(c)) {
                sb.append('�');
            } else {
                sb.append(c);
            }
        }
        sb.append('"');
    }

    private static void write(StringBuilder sb, Object value, int depth) {
        if (depth > 64) {
            throw new IllegalArgumentException("JSON nesting too deep");
        }
        if (value == null) {
            sb.append("null");
        } else if (value instanceof CharSequence text) {
            appendQuoted(sb, text);
        } else if (value instanceof Boolean bool) {
            sb.append(bool.booleanValue());
        } else if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                sb.append("null");
            } else if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                sb.append((long) d);
            } else {
                sb.append(d);
            }
        } else if (value instanceof Number number) {
            sb.append(number.toString());
        } else if (value instanceof java.nio.file.Path path) {
            appendQuoted(sb, path.toString());   // a Path is also an Iterable of its own elements
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendQuoted(sb, String.valueOf(entry.getKey()));
                sb.append(':');
                write(sb, entry.getValue(), depth + 1);
            }
            sb.append('}');
        } else if (value instanceof Iterable<?> items) {
            sb.append('[');
            boolean first = true;
            for (Object item : items) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                write(sb, item, depth + 1);
            }
            sb.append(']');
        } else if (value instanceof Object[] array) {
            write(sb, Arrays.asList(array), depth);
        } else {
            appendQuoted(sb, value.toString());
        }
    }
}
