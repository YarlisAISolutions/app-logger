/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * What the POSIX trust check needs to know about a path. The real implementation
 * reads the file system; tests supply a map, so every case runs on every OS.
 */
interface FileFacts {

    /**
     * Ownership and mode of one path, not following a final symlink.
     *
     * @param exists  whether the path exists
     * @param symlink whether the path itself is a symbolic link
     * @param uid     owner user id (-1 if unknown)
     * @param gid     owner group id (-1 if unknown)
     * @param mode    st_mode permission bits including setuid/setgid/sticky (e.g. 01777)
     */
    record Facts(boolean exists, boolean symlink, int uid, int gid, int mode) {

        static Facts missing() {
            return new Facts(false, false, -1, -1, 0);
        }
    }

    /** Ownership and mode of {@code path} (never follows a final symlink). */
    Facts stat(Path path) throws IOException;

    /** The canonical path with every symlink resolved ({@code toRealPath()}). */
    Path realPath(Path path) throws IOException;

    /** The real file system (needs the "unix" attribute view: Linux, macOS, other Unix). */
    FileFacts REAL = new FileFacts() {
        @Override
        public Facts stat(Path path) throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return Facts.missing();
            }
            int uid = ((Number) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS)).intValue();
            int gid = ((Number) Files.getAttribute(path, "unix:gid", LinkOption.NOFOLLOW_LINKS)).intValue();
            int mode = ((Number) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS)).intValue();
            return new Facts(true, Files.isSymbolicLink(path), uid, gid, mode & 07777);
        }

        @Override
        public Path realPath(Path path) throws IOException {
            return path.toRealPath();
        }
    };
}
