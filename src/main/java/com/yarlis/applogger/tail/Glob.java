/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * App Logger's own glob (SPEC §4). The pattern is normalised to {@code /}
 * separators (both {@code /} and {@code \} are separators on every OS) and split
 * into a fixed base directory and a relative pattern, which is compiled to a regex
 * matched against {@code /}-separated paths relative to the base.
 *
 * <ul>
 *   <li>{@code *} — any characters within one segment</li>
 *   <li>{@code ?} — one character (not a separator)</li>
 *   <li>{@code **} — any number of segments ({@code a/**}{@code /b} also matches {@code a/b})</li>
 *   <li>{@code [abc]}, {@code [a-z]}, {@code [!a]} / {@code [^a]} — character classes</li>
 *   <li>{@code {a,b}} — alternatives (may nest and contain other glob syntax)</li>
 * </ul>
 */
public final class Glob {

    /** Deepest directory level walked below the base directory. */
    public static final int MAX_DEPTH = 8;
    /** Upper bound on directory entries visited by one walk. */
    static final int MAX_VISITS = 100_000;

    private final String pattern;
    private final String base;
    private final String relative;
    private final Pattern regex;
    private final int depth;

    private Glob(String pattern, String base, String relative, Pattern regex, int depth) {
        this.pattern = pattern;
        this.base = base;
        this.relative = relative;
        this.regex = regex;
        this.depth = depth;
    }

    /** True when {@code path} contains any of {@code * ? [ {}. */
    public static boolean isGlob(String path) {
        if (path == null) {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '*' || c == '?' || c == '[' || c == '{') {
                return true;
            }
        }
        return false;
    }

    /** Compiles with the platform's case rule (case-insensitive on Windows). */
    public static Glob compile(String pattern) {
        return compile(pattern, Platform.isWindows());
    }

    /**
     * Compiles {@code pattern}.
     *
     * @throws IllegalArgumentException if the pattern is malformed (for example an unclosed {@code {})
     */
    public static Glob compile(String pattern, boolean ignoreCase) {
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("empty pattern");
        }
        String p = pattern.trim().replace('\\', '/');
        int firstGlob = -1;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '*' || c == '?' || c == '[' || c == '{') {
                firstGlob = i;
                break;
            }
        }
        String base;
        String rel;
        if (firstGlob < 0) {
            int cut = p.lastIndexOf('/');
            base = cut < 0 ? "" : p.substring(0, cut);
            rel = cut < 0 ? p : p.substring(cut + 1);
        } else {
            int cut = p.lastIndexOf('/', firstGlob);
            base = cut < 0 ? "" : p.substring(0, cut);
            rel = cut < 0 ? p : p.substring(cut + 1);
        }
        if (base.isEmpty() && p.startsWith("/")) {
            base = "/";
        } else if (base.length() == 2 && base.charAt(1) == ':' && Character.isLetter(base.charAt(0))) {
            base = base + "/";   // C:/*.log → drive root, not the drive's current directory
        }
        if (rel.isEmpty()) {
            throw new IllegalArgumentException("pattern ends with a separator");
        }
        if (!base.isEmpty()) {
            try {
                Path.of(base);
            } catch (InvalidPathException e) {
                throw new IllegalArgumentException("invalid base directory '" + base + "'");
            }
        }
        String regex = toRegex(rel);
        int flags = ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
        int depth;
        if (rel.contains("**") || rel.indexOf('{') >= 0) {
            depth = MAX_DEPTH;
        } else {
            depth = Math.min(MAX_DEPTH, (int) rel.chars().filter(c -> c == '/').count() + 1);
        }
        return new Glob(p, base, rel, Pattern.compile(regex, flags), depth);
    }

    /** Converts the relative part of a glob to a regular expression. */
    static String toRegex(String glob) {
        StringBuilder re = new StringBuilder(glob.length() * 2);
        int braces = 0;
        int i = 0;
        while (i < glob.length()) {
            char c = glob.charAt(i);
            switch (c) {
                case '*':
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                        i += 2;
                        // further stars: *** behaves like **
                        while (i < glob.length() && glob.charAt(i) == '*') {
                            i++;
                        }
                        if (i < glob.length() && glob.charAt(i) == '/') {
                            re.append("(?:[^/]*/)*");
                            i++;
                        } else {
                            re.append(".*");
                        }
                        continue;
                    }
                    re.append("[^/]*");
                    break;
                case '?':
                    re.append("[^/]");
                    break;
                case '[': {
                    int end = classEnd(glob, i);
                    if (end < 0) {
                        re.append("\\[");
                        break;
                    }
                    re.append(characterClass(glob.substring(i + 1, end)));
                    i = end + 1;
                    continue;
                }
                case '{':
                    braces++;
                    re.append("(?:");
                    break;
                case '}':
                    if (braces > 0) {
                        braces--;
                        re.append(')');
                    } else {
                        re.append("\\}");
                    }
                    break;
                case ',':
                    re.append(braces > 0 ? "|" : ",");
                    break;
                case '/':
                    re.append('/');
                    break;
                default:
                    if ("\\.^$|+()[]{}<>=!-&".indexOf(c) >= 0) {
                        re.append('\\');
                    }
                    re.append(c);
                    break;
            }
            i++;
        }
        if (braces != 0) {
            throw new IllegalArgumentException("unclosed '{'");
        }
        return re.toString();
    }

    /** Index of the {@code ]} that closes the class opened at {@code open}, or -1. */
    private static int classEnd(String glob, int open) {
        int j = open + 1;
        if (j < glob.length() && (glob.charAt(j) == '!' || glob.charAt(j) == '^')) {
            j++;
        }
        if (j < glob.length() && glob.charAt(j) == ']') {
            j++;  // a leading ] is literal
        }
        while (j < glob.length()) {
            char c = glob.charAt(j);
            if (c == ']') {
                return j;
            }
            if (c == '/') {
                return -1;
            }
            j++;
        }
        return -1;
    }

    private static String characterClass(String body) {
        StringBuilder sb = new StringBuilder("[");
        int k = 0;
        boolean negate = false;
        if (!body.isEmpty() && (body.charAt(0) == '!' || body.charAt(0) == '^')) {
            negate = true;
            sb.append('^');
            k = 1;
        }
        for (int j = k; j < body.length(); j++) {
            char c = body.charAt(j);
            if (c == '-' && j > k && j < body.length() - 1) {
                sb.append('-');   // range operator
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            } else {
                sb.append('\\').append(c);
            }
        }
        if (negate) {
            sb.append('/');
        }
        sb.append(']');
        return sb.toString();
    }

    /** The normalised pattern ({@code /} separators). */
    public String pattern() {
        return pattern;
    }

    /** The fixed base directory as written ({@code /} separators), {@code ""} for the current directory. */
    public String base() {
        return base;
    }

    /** The pattern below the base directory. */
    public String relative() {
        return relative;
    }

    /** How many directory levels below the base a walk descends. */
    public int depth() {
        return depth;
    }

    /** The compiled regex (for tests and diagnostics). */
    public Pattern regex() {
        return regex;
    }

    /** True when {@code relativePath} ({@code /}-separated, relative to the base) matches. */
    public boolean matches(String relativePath) {
        return regex.matcher(relativePath).matches();
    }

    /** The base directory resolved against {@code relativeTo}. */
    public Path baseDir(Path relativeTo) {
        if (base.isEmpty()) {
            return relativeTo;
        }
        Path b = Path.of(base);
        return b.isAbsolute() ? b : relativeTo.resolve(b);
    }

    /** {@link #walk(Path, boolean)} without following symlinked files. */
    public List<Path> walk(Path relativeTo) throws IOException {
        return walk(relativeTo, false);
    }

    /**
     * Walks the base directory (at most {@link #depth()} levels, unreadable directories
     * skipped) and returns every regular file whose relative path matches.
     *
     * <p>The configured base directory itself may be, or pass through, a symbolic link
     * (for example {@code /tmp} on macOS or {@code /srv/app/current}): it is resolved
     * first. Below it, symlinked directories are never entered, whatever
     * {@code followSymlinkedFiles} says. Returned paths keep the base as configured.
     *
     * @param followSymlinkedFiles also return symbolic links that point to a regular file
     */
    public List<Path> walk(Path relativeTo, boolean followSymlinkedFiles) throws IOException {
        Path configured = baseDir(relativeTo).toAbsolutePath().normalize();
        List<Path> found = new ArrayList<>();
        if (!Files.isDirectory(configured)) {
            return found;
        }
        Path root = configured.toRealPath();
        int[] visits = {0};
        Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), depth, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return ++visits[0] > MAX_VISITS ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (++visits[0] > MAX_VISITS) {
                    Log.debug("glob walk of " + root + " stopped after " + MAX_VISITS + " entries");
                    return FileVisitResult.TERMINATE;
                }
                // attrs are read without following links, so a symlink is never "regular" here
                boolean regular = attrs.isRegularFile()
                        || (followSymlinkedFiles && attrs.isSymbolicLink() && Files.isRegularFile(file));
                if (regular) {
                    Path relative = root.relativize(file);
                    String rel = relative.toString();
                    if (File.separatorChar != '/') {
                        rel = rel.replace(File.separatorChar, '/');
                    }
                    if (matches(rel)) {
                        found.add(configured.resolve(relative));
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        return found;
    }

    @Override
    public String toString() {
        return pattern;
    }
}
