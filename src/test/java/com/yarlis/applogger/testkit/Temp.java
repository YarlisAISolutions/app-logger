/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.testkit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** Temporary files for tests. Everything created here is removed after each test. */
public final class Temp {

    private static final List<Path> CREATED = new ArrayList<>();

    private Temp() {
    }

    /** Creates a fresh temporary directory. The name contains a space on purpose. */
    public static Path dir() {
        try {
            Path dir = Files.createTempDirectory("app logger test ");
            synchronized (CREATED) {
                CREATED.add(dir);
            }
            return dir.toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes {@code content} as UTF-8 to {@code dir/name} (creating parent directories). */
    public static Path file(Path dir, String name, String content) {
        return file(dir, name, content, StandardCharsets.UTF_8);
    }

    public static Path file(Path dir, String name, String content, Charset charset) {
        return file(dir, name, content.getBytes(charset));
    }

    public static Path file(Path dir, String name, byte[] content) {
        try {
            Path file = dir.resolve(name);
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.write(file, content);
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Appends UTF-8 text to an existing file, the way an application appends to its log. */
    public static void append(Path file, String content) {
        try {
            Files.write(file, content.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Deletes everything created through this class. Called by the runner after each test. */
    public static void cleanup() {
        List<Path> dirs;
        synchronized (CREATED) {
            dirs = new ArrayList<>(CREATED);
            CREATED.clear();
        }
        for (Path dir : dirs) {
            deleteTree(dir);
        }
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    quietDelete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    quietDelete(dir);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // best effort: a file still held open on Windows must not fail the run
        }
    }

    private static void quietDelete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best effort
        }
    }
}
