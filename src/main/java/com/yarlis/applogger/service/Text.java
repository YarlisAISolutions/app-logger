/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

/**
 * Small, pure text helpers shared by the renderers: path spelling per target OS,
 * XML escaping, POSIX shell quoting and Windows command-line quoting.
 */
final class Text {

    private Text() {
    }

    // ------------------------------------------------------------------ paths

    /**
     * A path spelled for a Unix definition. Identical to {@code toString()} on Unix;
     * on a Windows host (unit tests) backslashes become slashes.
     */
    static String unixPath(Path path) {
        if (path == null) {
            return "";
        }
        String text = path.toString();
        return File.separatorChar == '\\' ? text.replace('\\', '/') : text;
    }

    /** A path spelled for a Windows definition: forward slashes become backslashes. */
    static String windowsPath(Path path) {
        return path == null ? "" : path.toString().replace('/', '\\');
    }

    // ------------------------------------------------------------------ XML

    /** Escapes text for XML element content and attribute values. */
    static String xml(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&apos;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ POSIX shell

    /** Quotes one argument for a POSIX shell, only when needed. */
    static String sh(String arg) {
        if (!arg.isEmpty() && arg.matches("[A-Za-z0-9_./=:,+@%^-]+")) {
            return arg;
        }
        return "'" + arg.replace("'", "'\"'\"'") + "'";
    }

    /** Joins arguments into a copy-pasteable POSIX shell command. */
    static String sh(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (String arg : args) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(sh(arg));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Windows command line

    /**
     * Quotes one argument for a Windows command line parsed by the Microsoft C
     * runtime ({@code CommandLineToArgvW} rules, which {@code java.exe} uses).
     *
     * @param force always wrap in double quotes (used for paths)
     */
    static String win(String arg, boolean force) {
        boolean needs = force || arg.isEmpty() || arg.chars().anyMatch(c -> c == ' ' || c == '\t' || c == '"');
        if (!needs) {
            return arg;
        }
        StringBuilder sb = new StringBuilder("\"");
        int backslashes = 0;
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '\\') {
                backslashes++;
                continue;
            }
            if (c == '"') {
                sb.append("\\".repeat(backslashes * 2 + 1)).append('"');
            } else {
                sb.append("\\".repeat(backslashes)).append(c);
            }
            backslashes = 0;
        }
        // Backslashes before the closing quote must be doubled.
        sb.append("\\".repeat(backslashes * 2)).append('"');
        return sb.toString();
    }

    /** Joins already-quoted Windows arguments. */
    static String joinWin(List<String> quoted) {
        return String.join(" ", quoted);
    }
}
