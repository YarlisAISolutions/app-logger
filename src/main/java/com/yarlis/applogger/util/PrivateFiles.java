/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/**
 * Writes files that may hold a secret (the configuration file contains the API token).
 */
public final class PrivateFiles {

    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rw-------");

    private PrivateFiles() {
    }

    /**
     * Writes {@code content} to {@code file}, readable and writable by the owner only
     * on POSIX file systems (mode {@code 600}). The permissions are applied before any
     * content is written, so the secret is never briefly world-readable. On Windows
     * the file inherits the access control list of its directory. A symbolic link at
     * {@code file} is refused instead of followed.
     */
    public static void write(Path file, byte[] content) throws IOException {
        if (Files.isSymbolicLink(file)) {
            throw new IOException("refusing to write through a symbolic link: " + file);
        }
        if (supportsPosix(file)) {
            if (Files.notExists(file)) {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
            }
            Files.setPosixFilePermissions(file, OWNER_ONLY);   // also tightens a file that already existed
        }
        Files.write(file, content);
    }

    /** True when {@code file}'s file system has POSIX permissions (Linux, macOS, BSD). */
    public static boolean supportsPosix(Path file) {
        return file.getFileSystem().supportedFileAttributeViews().contains("posix");
    }
}
