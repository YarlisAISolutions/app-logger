/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Warnings for a Windows system service (LocalSystem) whose files live where
 * non-administrators may be able to change or read them. Windows ACLs are not
 * inspected; the check is by location. Pure: no I/O.
 */
final class WindowsTrust {

    private WindowsTrust() {
    }

    /**
     * @param env environment lookup ({@code ProgramFiles}, {@code ProgramFiles(x86)},
     *            {@code SystemRoot}, {@code ProgramData})
     * @return warning lines (empty = nothing to say)
     */
    static List<String> warnings(Function<String, String> env, Path java, Path jar, Path config) {
        List<String> safeRoots = new ArrayList<>();
        for (String name : List.of("ProgramFiles", "ProgramFiles(x86)", "SystemRoot")) {
            String value = env.apply(name);
            if (value != null && !value.isBlank()) {
                safeRoots.add(normalize(value));
            }
        }
        Set<String> folders = new LinkedHashSet<>();
        for (Path file : new Path[]{java, jar, config}) {
            if (file == null) {
                continue;
            }
            String text = normalize(Text.windowsPath(file));
            boolean safe = false;
            for (String root : safeRoots) {
                safe |= text.startsWith(root + "\\");
            }
            if (!safe) {
                String full = Text.windowsPath(file);
                int slash = full.lastIndexOf('\\');
                folders.add(slash > 0 ? full.substring(0, slash) : full);
            }
        }
        List<String> warnings = new ArrayList<>();
        for (String folder : folders) {
            warnings.add("WARNING: " + folder + " is outside Program Files and the Windows folder. The service runs as"
                    + " LocalSystem, so only Administrators must be able to modify that folder. 'C:\\Program Files\\...'"
                    + " is safe; folders created directly under C:\\ and user profiles are writable by other accounts"
                    + " by default. Check with: icacls \"" + folder + "\"");
        }
        String programData = env.apply("ProgramData");
        if (config != null && programData != null && !programData.isBlank()
                && normalize(Text.windowsPath(config)).startsWith(normalize(programData) + "\\")) {
            warnings.add("WARNING: the config " + Text.windowsPath(config) + " is under " + programData
                    + ", which Users can read by default; a token in it is readable by every local user."
                    + " Restrict it with: icacls \"" + Text.windowsPath(config)
                    + "\" /inheritance:r /grant:r Administrators:F SYSTEM:F");
        }
        return warnings;
    }

    private static String normalize(String path) {
        String text = path.trim().replace('/', '\\').toLowerCase(Locale.ROOT);
        while (text.endsWith("\\")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }
}
