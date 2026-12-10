/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * File facts from a map. Paths not in the map exist, are owned by root:root and have
 * mode 0755 (a trusted tree), unless {@link #defaultFacts} is changed.
 */
final class FakeFileFacts implements FileFacts {

    final Map<Path, Facts> facts = new HashMap<>();
    final Map<Path, Path> links = new HashMap<>();
    Facts defaultFacts = new Facts(true, false, 0, 0, 0755);

    FakeFileFacts set(String path, int uid, int gid, int mode) {
        facts.put(Path.of(path), new Facts(true, false, uid, gid, mode));
        return this;
    }

    FakeFileFacts set(Path path, int uid, int gid, int mode) {
        facts.put(path, new Facts(true, false, uid, gid, mode));
        return this;
    }

    FakeFileFacts missing(String path) {
        facts.put(Path.of(path), Facts.missing());
        return this;
    }

    /** {@code link} resolves to {@code target}; everything below a linked directory follows it. */
    FakeFileFacts link(String link, String target) {
        links.put(Path.of(link), Path.of(target));
        facts.put(Path.of(link), new Facts(true, true, 0, 0, 0777));
        return this;
    }

    @Override
    public Facts stat(Path path) throws IOException {
        return facts.getOrDefault(path, defaultFacts);
    }

    @Override
    public Path realPath(Path path) throws IOException {
        Facts f = facts.get(path);
        if (f != null && !f.exists()) {
            throw new java.nio.file.NoSuchFileException(path.toString());
        }
        for (Map.Entry<Path, Path> e : links.entrySet()) {
            if (path.startsWith(e.getKey())) {
                return e.getValue().resolve(e.getKey().relativize(path).toString());
            }
        }
        return path;
    }
}
