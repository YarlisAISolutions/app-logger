/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * Runs Windows PowerShell scripts without any Win32 argument quoting: the script
 * travels Base64-encoded (UTF-16LE) in {@code -EncodedCommand}.
 */
public final class PowerShell {

    /** First lines of every script. */
    public static final String PRELUDE = "$ErrorActionPreference = 'Stop'\n$ProgressPreference = 'SilentlyContinue'\n";

    private PowerShell() {
    }

    /** {@code powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand <b64>}. */
    public static List<String> command(String script) {
        return List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-EncodedCommand", encode(script));
    }

    /** Base64 of the UTF-16LE bytes of {@code script}, as {@code -EncodedCommand} expects. */
    public static String encode(String script) {
        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
    }

    /** Inverse of {@link #encode}; used to show and test scripts. */
    public static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_16LE);
    }

    /** If {@code command} is a {@link #command} invocation, its script; otherwise {@code null}. */
    public static String scriptOf(List<String> command) {
        int i = command.indexOf("-EncodedCommand");
        if (command.isEmpty() || !isPowerShell(command.get(0)) || i < 0 || i + 1 >= command.size()) {
            return null;
        }
        return decode(command.get(i + 1));
    }

    /** {@code powershell.exe}, bare or as an absolute path. */
    static boolean isPowerShell(String program) {
        String name = program.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        return name.equalsIgnoreCase("powershell.exe");
    }

    /**
     * A single-quoted PowerShell string literal. Inside single quotes nothing is
     * expanded; the only special characters are the quote characters themselves
     * (PowerShell also treats U+2018..U+201B as single quotes), escaped by doubling.
     */
    public static String quote(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('\'');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\'' || c == '\u2018' || c == '\u2019' || c == '\u201A' || c == '\u201B') {
                sb.append(c);
            }
            sb.append(c);
        }
        return sb.append('\'').toString();
    }
}
