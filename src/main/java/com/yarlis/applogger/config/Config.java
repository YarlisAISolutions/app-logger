/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * A complete, validated configuration. Immutable.
 *
 * @param file     the file it was loaded from, or {@code null} for an in-memory (ad-hoc) configuration
 * @param server   {@code [server]}
 * @param defaults {@code [defaults]}
 * @param log      {@code [log]}
 * @param sources  sources in file order (1–100)
 */
public record Config(Path file, ServerConfig server, Defaults defaults, LogConfig log, List<SourceConfig> sources) {

    /** Maximum number of sources. */
    public static final int MAX_SOURCES = 100;

    public Config {
        if (server == null || defaults == null || log == null || sources == null) {
            throw new IllegalArgumentException("incomplete configuration");
        }
        sources = List.copyOf(sources);
    }

    /** The source called {@code name} (case-sensitive). */
    public Optional<SourceConfig> source(String name) {
        for (SourceConfig source : sources) {
            if (source.name().equals(name)) {
                return Optional.of(source);
            }
        }
        return Optional.empty();
    }
}
