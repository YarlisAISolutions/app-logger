/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import com.yarlis.applogger.util.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Turns a configured {@code path} (literal file or glob) into the concrete files to
 * tail. Re-run on every scan, so rotation needs no special handling.
 */
public final class PathResolver {

    private PathResolver() {
    }

    /** Resolves with the platform's case rule for globs. */
    public static List<Path> resolve(String path, Path baseDir, boolean all, int maxFiles) throws IOException {
        return resolve(path, baseDir, all, maxFiles, Platform.isWindows(), false);
    }

    /** Resolves with the platform's case rule for globs. */
    public static List<Path> resolve(String path, Path baseDir, boolean all, int maxFiles, boolean ignoreCase)
            throws IOException {
        return resolve(path, baseDir, all, maxFiles, ignoreCase, false);
    }

    /** Message for a literal path that is a symbolic link while {@code follow-symlinks} is off. */
    public static String symlinkRefused(Path file) {
        return file + " is a symbolic link; set follow-symlinks = true for this source if you trust it";
    }

    /**
     * @param path       literal path or glob
     * @param baseDir    directory relative paths resolve against
     * @param all        {@code true} for {@code match = all}, {@code false} for {@code newest}
     * @param maxFiles   with {@code all}: keep the newest N
     * @param ignoreCase case-insensitive glob matching
     * @param followSymlinks accept a final path component that is a symbolic link; when
     *                   {@code false} a literal symlink is an error and symlinked glob matches are skipped.
     *                   Parent directories are followed either way; symlinked directories below a glob's
     *                   base are never walked.
     * @return absolute, normalised paths; newest first; empty when nothing matches
     * @throws IOException when a literal path exists but is not a regular file (or is a refused symlink),
     *                     or the walk fails
     */
    public static List<Path> resolve(String path, Path baseDir, boolean all, int maxFiles, boolean ignoreCase,
                                     boolean followSymlinks) throws IOException {
        return resolve(path, baseDir, all, maxFiles, ignoreCase, followSymlinks, Files::getLastModifiedTime);
    }

    /** Reads a file's modification time; a seam so tests can make one match fail. */
    @FunctionalInterface
    interface ModifiedTime {
        FileTime of(Path file) throws IOException;
    }

    static List<Path> resolve(String path, Path baseDir, boolean all, int maxFiles, boolean ignoreCase,
                              boolean followSymlinks, ModifiedTime modifiedTime) throws IOException {
        if (!Glob.isGlob(path)) {
            Path file = baseDir.resolve(Path.of(path)).toAbsolutePath().normalize();
            if (!followSymlinks && Files.isSymbolicLink(file)) {
                throw new IOException(symlinkRefused(file));
            }
            LinkOption[] options = followSymlinks ? new LinkOption[0] : new LinkOption[] {LinkOption.NOFOLLOW_LINKS};
            if (Files.isRegularFile(file, options)) {
                return List.of(file);
            }
            if (Files.exists(file)) {
                throw new IOException("not a regular file: " + file);
            }
            return List.of();
        }
        Glob glob = Glob.compile(path, ignoreCase);
        List<Candidate> candidates = new ArrayList<>();
        for (Path file : glob.walk(baseDir, followSymlinks)) {
            try {
                FileTime modified = modifiedTime.of(file);
                candidates.add(new Candidate(file.toAbsolutePath().normalize(), modified.toMillis()));
            } catch (NoSuchFileException e) {
                // deleted between the walk and now
            } catch (IOException e) {
                // One match whose attributes cannot be read (permissions, a locked file) must not
                // drop the readable ones: rank it oldest and let the read report its own error.
                candidates.add(new Candidate(file.toAbsolutePath().normalize(), Long.MIN_VALUE));
            }
        }
        // newest first; ties: lexicographically greatest path first
        candidates.sort(Comparator.comparingLong(Candidate::modified)
                .thenComparing(c -> c.path().toString())
                .reversed());
        int limit = all ? Math.max(1, maxFiles) : 1;
        List<Path> result = new ArrayList<>();
        for (int i = 0; i < candidates.size() && i < limit; i++) {
            result.add(candidates.get(i).path());
        }
        return result;
    }

    private record Candidate(Path path, long modified) {
    }
}
