/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Builds an in-memory {@link Config} from command-line options
 * ({@code applogger run --file … --lines … --interval … --port … --host … --token …}).
 */
public final class AdHocConfig {

    private AdHocConfig() {
    }

    /**
     * @param files    one or more paths or globs (relative to {@code cwd})
     * @param lines    {@code --lines} text or {@code null}
     * @param interval {@code --interval} text or {@code null}
     * @param host     {@code --host} or {@code null}
     * @param port     {@code --port} text or {@code null}
     * @param token    {@code --token} or {@code null}
     * @param cwd      directory relative paths resolve against
     */
    public static Config build(List<String> files, String lines, String interval, String host, String port,
                               String token, Path cwd) throws ConfigException {
        if (files == null || files.isEmpty()) {
            throw new ConfigException("at least one --file is required");
        }
        if (files.size() > Config.MAX_SOURCES) {
            throw new ConfigException("too many --file options (maximum " + Config.MAX_SOURCES + ")");
        }
        Defaults d = Defaults.DEFAULT;
        int n = d.lines();
        Duration every = d.interval();
        int p = ServerConfig.DEFAULT_PORT;
        try {
            if (lines != null) {
                n = Values.parseInt(lines, Defaults.MIN_LINES, Defaults.MAX_LINES);
            }
        } catch (IllegalArgumentException e) {
            throw new ConfigException("--lines: " + e.getMessage());
        }
        try {
            if (interval != null) {
                every = Values.parseInterval(interval);
            }
        } catch (IllegalArgumentException e) {
            throw new ConfigException("--interval: " + e.getMessage());
        }
        try {
            if (port != null) {
                p = Values.parseInt(port, 0, 65535);
            }
        } catch (IllegalArgumentException e) {
            throw new ConfigException("--port: " + e.getMessage());
        }
        String tokenProblem = token == null || token.isEmpty() ? null : ServerConfig.tokenProblem(token);
        if (tokenProblem != null) {
            throw new ConfigException("--token: " + tokenProblem);
        }
        if (host != null && (host.isBlank() || host.chars().anyMatch(Character::isWhitespace))) {
            throw new ConfigException("--host: '" + host + "' is not a valid host");
        }
        Defaults defaults = new Defaults(n, every, d.charset(), d.maxLineLength(), d.maxScanBytes(),
                d.match(), d.maxFiles());
        List<SourceConfig> sources = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (String file : files) {
            if (file == null || file.isBlank()) {
                throw new ConfigException("--file: empty path");
            }
            String name = uniqueName(deriveName(file), used);
            sources.add(SourceConfig.of(name, file.trim(), cwd, defaults));
        }
        ServerConfig server = new ServerConfig(host, p, token, false, true, null);
        return new Config(null, server, defaults, LogConfig.DEFAULT, sources);
    }

    /**
     * Derives a valid source name from a path: the file name without its extension,
     * with invalid characters replaced by {@code -}. Globs and empty results give {@code log}.
     */
    public static String deriveName(String path) {
        String text = path.trim();
        int cut = Math.max(text.lastIndexOf('/'), text.lastIndexOf('\\'));
        String base = cut >= 0 ? text.substring(cut + 1) : text;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        StringBuilder sb = new StringBuilder();
        for (char c : base.toCharArray()) {
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            sb.append(ok ? c : '-');
        }
        String name = sb.toString().replaceAll("-{2,}", "-").replaceAll("\\.{2,}", ".");
        while (!name.isEmpty() && !Character.isLetterOrDigit(name.charAt(0))) {
            name = name.substring(1);
        }
        while (name.endsWith("-") || name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.length() > 56) {
            name = name.substring(0, 56);
        }
        return name.isEmpty() ? "log" : name.toLowerCase(Locale.ROOT);
    }

    private static String uniqueName(String name, Set<String> used) {
        String candidate = name;
        for (int i = 2; !used.add(candidate); i++) {
            candidate = name + "-" + i;
        }
        return candidate;
    }
}
