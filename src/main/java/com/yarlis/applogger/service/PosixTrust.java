/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides whether a system (root) service may run a given java, JAR and config on
 * Linux, macOS and other Unix systems. A root service must only run files that only
 * root can change: the file and every directory above it must be owned by uid 0 and
 * must not be writable by anyone else. Pure apart from the {@link FileFacts} seam.
 */
final class PosixTrust {

    /** Group id of {@code admin} on macOS, whose members may already become root. */
    static final int MAC_ADMIN_GID = 80;

    private static final int S_ISVTX = 01000;
    private static final int GROUP_WRITE = 020;
    private static final int OTHER_WRITE = 02;

    /** One unsafe path. */
    record Problem(Path path, String facts, String reason) {
    }

    /**
     * Outcome: the real (symlink-free) paths to put into the service definition, and
     * every problem found (empty = trusted).
     */
    record Result(Path java, Path jar, Path config, List<Problem> problems) {

        boolean trusted() {
            return problems.isEmpty();
        }
    }

    private PosixTrust() {
    }

    /**
     * @param facts the file system
     * @param mac   whether the {@code admin} group (gid 80) may also have group write access
     */
    static Result check(FileFacts facts, boolean mac, Path java, Path jar, Path config) {
        Map<Path, Problem> problems = new LinkedHashMap<>();
        Path realJava = inspect(facts, mac, java, problems);
        Path realJar = inspect(facts, mac, jar, problems);
        Path realConfig = inspect(facts, mac, config, problems);
        return new Result(realJava, realJar, realConfig, List.copyOf(problems.values()));
    }

    /** Checks {@code file} and every parent directory up to the root; returns its real path. */
    private static Path inspect(FileFacts facts, boolean mac, Path file, Map<Path, Problem> problems) {
        if (file == null) {
            return null;
        }
        Path real;
        try {
            real = facts.realPath(file);
        } catch (IOException | RuntimeException e) {
            problems.putIfAbsent(file, new Problem(file, "", "cannot be resolved: " + Log.describe(e)));
            return file;
        }
        boolean first = true;
        for (Path p = real; p != null; p = p.getParent()) {
            if (!problems.containsKey(p)) {
                Problem problem = judge(facts, mac, p, !first);
                if (problem != null) {
                    problems.put(p, problem);
                }
            }
            first = false;
        }
        return real;
    }

    private static Problem judge(FileFacts facts, boolean mac, Path path, boolean directory) {
        FileFacts.Facts f;
        try {
            f = facts.stat(path);
        } catch (IOException | RuntimeException e) {
            return new Problem(path, "", "cannot be inspected: " + Log.describe(e));
        }
        if (!f.exists()) {
            return new Problem(path, "", "does not exist");
        }
        String described = describe(f);
        List<String> reasons = new ArrayList<>();
        if (f.symlink()) {
            reasons.add("is a symbolic link");
        }
        if (f.uid() != 0) {
            reasons.add("is not owned by root");
        }
        boolean sticky = directory && (f.mode() & S_ISVTX) != 0 && f.uid() == 0;
        if ((f.mode() & OTHER_WRITE) != 0 && !sticky) {
            reasons.add("is writable by every user");
        }
        if ((f.mode() & GROUP_WRITE) != 0 && f.gid() != 0 && !(mac && f.gid() == MAC_ADMIN_GID) && !sticky) {
            reasons.add("is writable by group " + f.gid());
        }
        return reasons.isEmpty() ? null : new Problem(path, described, String.join(", ", reasons));
    }

    /** {@code owner uid 1000, gid 1000, mode 0644 (rw-r--r--)}. */
    static String describe(FileFacts.Facts f) {
        return "owner uid " + f.uid() + ", gid " + f.gid() + ", mode " + String.format("%04o", f.mode())
                + " (" + symbolic(f.mode()) + ")";
    }

    /** {@code rwxr-xr-t} style permission string. */
    static String symbolic(int mode) {
        char[] c = "rwxrwxrwx".toCharArray();
        for (int i = 0; i < 9; i++) {
            if ((mode & (1 << (8 - i))) == 0) {
                c[i] = '-';
            }
        }
        if ((mode & 04000) != 0) {
            c[2] = c[2] == 'x' ? 's' : 'S';
        }
        if ((mode & 02000) != 0) {
            c[5] = c[5] == 'x' ? 's' : 'S';
        }
        if ((mode & S_ISVTX) != 0) {
            c[8] = c[8] == 'x' ? 't' : 'T';
        }
        return new String(c);
    }

    /**
     * The user-facing report.
     *
     * @param warning {@code true} when installing anyway ({@code --force}, print, dry run)
     */
    static String report(Result result, boolean mac, boolean warning) {
        String group = mac ? "wheel" : "root";
        StringBuilder sb = new StringBuilder();
        sb.append(warning ? "WARNING: these files are not safe for a system service:"
                : "Refusing to install a system service: these files are not safe to run as root:");
        for (Problem p : result.problems()) {
            sb.append("\n  ").append(p.path()).append(" - ").append(p.reason());
            if (!p.facts().isEmpty()) {
                sb.append(" (").append(p.facts()).append(')');
            }
        }
        sb.append("\nThe service runs as root: whoever can change these files can run code or read any file as root.");
        sb.append("\nFix it in one of these ways:");
        sb.append("\n  - install App Logger in a root-owned location such as /opt or /usr/local and keep the config in")
                .append(" /etc/applogger; extract release archives as root (sudo tar -xzf applogger-*.tar.gz -C /opt);");
        sb.append("\n  - or make the listed paths root-owned and not writable by others:")
                .append(" sudo chown -R root:").append(group).append(" <dir>; sudo chmod -R go-w <dir>.");
        if (!warning) {
            sb.append("\nTo install anyway (not recommended), add --force.");
        }
        return sb.toString();
    }
}
