/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.Platform;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Resolves the helper programs App Logger runs to absolute paths. On Windows,
 * CreateProcess searches the current directory before System32 for a bare name, so
 * an elevated command run in a folder others can write could execute a planted
 * {@code whoami.exe}. Pure: existence is checked through a predicate.
 */
final class Programs {

    private static final List<String> WINDOWS_SYSTEM32 = List.of("whoami", "schtasks", "sc", "cmd");

    private static final Map<String, List<String>> UNIX = Map.of(
            "systemctl", List.of("/usr/bin/systemctl", "/bin/systemctl"),
            "launchctl", List.of("/bin/launchctl"),
            "id", List.of("/usr/bin/id", "/bin/id"));

    private Programs() {
    }

    /**
     * @param program the program as written in a command ({@code whoami}, {@code sc.exe}, {@code systemctl})
     * @param env     environment lookup (for {@code SystemRoot})
     * @param exists  whether a candidate file exists
     * @return the absolute path when a known location exists, else {@code program} unchanged
     */
    static String resolve(String program, Platform.OS os, Function<String, String> env, Predicate<Path> exists) {
        if (os == Platform.OS.WINDOWS) {
            String base = program.toLowerCase(Locale.ROOT);
            if (base.endsWith(".exe")) {
                base = base.substring(0, base.length() - 4);
            }
            if (base.contains("\\") || base.contains("/")) {
                return program;
            }
            String systemRoot = env.apply("SystemRoot");
            if (systemRoot == null || systemRoot.isBlank()) {
                return program;
            }
            Path system32 = Path.of(systemRoot.trim()).resolve("System32");
            Path candidate = null;
            if (base.equals("powershell")) {
                candidate = system32.resolve("WindowsPowerShell").resolve("v1.0").resolve("powershell.exe");
            } else if (WINDOWS_SYSTEM32.contains(base)) {
                candidate = system32.resolve(base + ".exe");
            }
            return candidate != null && exists.test(candidate) ? candidate.toString() : program;
        }
        for (String candidate : UNIX.getOrDefault(program, List.of())) {
            if (exists.test(Path.of(candidate))) {
                return candidate;
            }
        }
        return program;
    }
}
