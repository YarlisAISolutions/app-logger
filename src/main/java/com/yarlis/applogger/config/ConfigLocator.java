/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.util.Platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Finds the configuration file (SPEC §3 "Config file lookup").
 *
 * <p>An explicit choice ({@code --config} or {@code APPLOGGER_CONFIG}) is returned
 * even when the file does not exist, so the user gets a clear "file not found"
 * error instead of silently running with a different file.
 */
public final class ConfigLocator {

    /** Conventional file name. */
    public static final String FILE_NAME = "applogger.conf";
    /** Environment variable that names the config file. */
    public static final String ENV = "APPLOGGER_CONFIG";

    private ConfigLocator() {
    }

    /** Lookup with the real environment and working directory. */
    public static Optional<Path> find(String explicit) {
        return find(explicit, System::getenv, Path.of("").toAbsolutePath(), Platform.dirs(), Platform.appHome());
    }

    /**
     * Pure lookup.
     *
     * @param explicit value of {@code --config}, or {@code null}
     * @param env      environment lookup
     * @param cwd      working directory
     * @param dirs     conventional directories
     * @param appHome  release-archive home, or {@code null}
     */
    public static Optional<Path> find(String explicit, Function<String, String> env, Path cwd,
                                      Platform.Dirs dirs, Path appHome) {
        if (explicit != null && !explicit.isBlank()) {
            return Optional.of(cwd.resolve(expandHome(explicit.trim())).normalize());
        }
        String fromEnv = env == null ? null : env.apply(ENV);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Optional.of(cwd.resolve(expandHome(fromEnv.trim())).normalize());
        }
        for (Path candidate : candidates(cwd, dirs, appHome)) {
            if (Files.isRegularFile(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /** {@code ~}, {@code ~/x} and {@code ~\\x} refer to the user's home directory. */
    private static String expandHome(String value) {
        if (value.equals("~") || value.startsWith("~/") || value.startsWith("~\\")) {
            return Platform.userHome() + value.substring(1);
        }
        return value;
    }

    /** The implicit locations, in lookup order (for "not found" messages). */
    public static List<Path> candidates(Path cwd, Platform.Dirs dirs, Path appHome) {
        List<Path> list = new ArrayList<>();
        list.add(cwd.resolve(FILE_NAME));
        if (dirs != null) {
            list.add(dirs.userConfig().resolve(FILE_NAME));
            list.add(dirs.systemConfig().resolve(FILE_NAME));
        }
        if (appHome != null) {
            list.add(appHome.resolve("conf").resolve(FILE_NAME));
        }
        return list;
    }

    /** {@link #candidates(Path, Platform.Dirs, Path)} for the current process. */
    public static List<Path> candidates() {
        return candidates(Path.of("").toAbsolutePath(), Platform.dirs(), Platform.appHome());
    }
}
