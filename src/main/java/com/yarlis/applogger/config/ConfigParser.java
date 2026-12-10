/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.tail.Glob;
import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Parser for {@code applogger.conf} (SPEC §3). INI-like, backslashes literal, no
 * quoting, no inline comments. All problems are collected and reported together
 * with file name and line number.
 */
public final class ConfigParser {

    /** Largest configuration file accepted. */
    static final long MAX_FILE_BYTES = 1024L * 1024;

    static final Set<String> SERVER_KEYS =
            Set.of("host", "port", "token", "allow-anonymous", "dashboard", "cors-origin");
    static final Set<String> DEFAULT_KEYS =
            Set.of("lines", "interval", "charset", "max-line-length", "max-scan-bytes", "match", "max-files",
                    "follow-symlinks");
    static final Set<String> LOG_KEYS = Set.of("level", "file", "max-size", "keep");
    static final Set<String> SOURCE_ONLY_KEYS = Set.of("path", "label", "include", "exclude");
    private static final Pattern VARIABLE_NAME = Pattern.compile("[A-Za-z0-9_.-]+");

    private record Entry(String value, int line) {
    }

    private static final class Section {
        final String kind;      // server, defaults, log, source
        final String name;      // source name
        final int line;
        final Map<String, Entry> entries = new LinkedHashMap<>();

        Section(String kind, String name, int line) {
            this.kind = kind;
            this.name = name;
            this.line = line;
        }

        String title() {
            return "source".equals(kind) ? "[source:" + name + "]" : "[" + kind + "]";
        }
    }

    private final String fileName;
    private final Path file;
    private final Path baseDir;
    private final Function<String, String> env;
    private final Function<String, String> properties;
    private final Path home;
    private final List<ConfigException.Problem> problems = new ArrayList<>();

    private ConfigParser(Path file, Path baseDir, Function<String, String> env,
                         Function<String, String> properties, Path home) {
        this.file = file;
        this.fileName = file == null ? "config" : file.toString();
        this.baseDir = baseDir;
        this.env = env == null ? name -> null : env;
        this.properties = properties == null ? name -> null : properties;
        this.home = home;
    }

    /** Reads and parses {@code file} using the process environment and system properties. */
    public static Config load(Path file) throws ConfigException {
        String text = read(file);
        return parse(text, file, System::getenv, System::getProperty, Platform.userHome());
    }

    /** Parses {@code text} as if it had been read from {@code file} (may be {@code null}). */
    public static Config parse(String text, Path file) throws ConfigException {
        return parse(text, file, System::getenv, System::getProperty, Platform.userHome());
    }

    /**
     * Fully injectable parse, for tests.
     *
     * @param text       file content
     * @param file       where it came from ({@code null}: relative paths resolve against the working directory)
     * @param env        environment lookup for {@code ${NAME}}
     * @param properties system-property lookup for {@code ${NAME}} (consulted when env has no value)
     * @param home       the user's home directory for {@code ~} expansion
     */
    public static Config parse(String text, Path file, Function<String, String> env,
                               Function<String, String> properties, Path home) throws ConfigException {
        Path base;
        if (file == null) {
            base = Path.of("").toAbsolutePath();
        } else {
            Path parent = file.toAbsolutePath().normalize().getParent();
            base = parent == null ? Path.of("").toAbsolutePath() : parent;
        }
        ConfigParser parser = new ConfigParser(file, base, env, properties, home == null ? Platform.userHome() : home);
        return parser.run(text);
    }

    /** Reads a config file as strict UTF-8. */
    static String read(Path file) throws ConfigException {
        if (!Files.exists(file)) {
            throw new ConfigException(List.of(new ConfigException.Problem(file.toString(), 0, "file not found")));
        }
        if (!Files.isRegularFile(file)) {
            throw new ConfigException(List.of(new ConfigException.Problem(file.toString(), 0, "not a regular file")));
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new ConfigException(List.of(new ConfigException.Problem(file.toString(), 0,
                        "file is larger than " + Values.formatSize(MAX_FILE_BYTES))));
            }
            byte[] bytes = Files.readAllBytes(file);
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ConfigException(List.of(new ConfigException.Problem(file.toString(), 0,
                    "not valid UTF-8 text")));
        } catch (IOException e) {
            throw new ConfigException(List.of(new ConfigException.Problem(file.toString(), 0,
                    "cannot read: " + Log.describe(e))));
        }
    }

    // ------------------------------------------------------------------ pass 1: syntax

    private Config run(String text) throws ConfigException {
        Map<String, Section> fixed = new LinkedHashMap<>();
        List<Section> sources = new ArrayList<>();
        Map<String, Section> sourcesByName = new LinkedHashMap<>();
        Section ignored = new Section("ignored", null, 0);
        Section current = null;

        String[] lines = (text == null ? "" : text).split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            int no = i + 1;
            String raw = lines[i];
            if (i == 0 && raw.startsWith("﻿")) {
                raw = raw.substring(1);
            }
            if (raw.endsWith("\r")) {
                raw = raw.substring(0, raw.length() - 1);
            }
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                continue;
            }
            if (line.startsWith("[")) {
                current = sectionHeader(line, no, fixed, sources, sourcesByName, ignored);
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 0) {
                problem(no, "expected 'key = value' or '[section]' but found '" + shorten(line) + "'");
                continue;
            }
            String key = line.substring(0, eq).strip().toLowerCase(Locale.ROOT);
            String value = line.substring(eq + 1).strip();
            if (key.isEmpty()) {
                problem(no, "missing key before '='");
                continue;
            }
            if (current == null) {
                problem(no, "'" + key + "' must be inside a section such as [server] or [source:<name>]");
                continue;
            }
            if (current == ignored) {
                continue;
            }
            if (!allowed(current.kind, key)) {
                problem(no, "unknown key '" + key + "' in " + current.title());
                continue;
            }
            Entry previous = current.entries.get(key);
            if (previous != null) {
                problem(no, "duplicate key '" + key + "' in " + current.title()
                        + " (first set on line " + previous.line() + ")");
                continue;
            }
            // a failed expansion is recorded with a null value so it is not reported again as "missing"
            current.entries.put(key, new Entry(expand(value, no), no));
        }

        // ------------------------------------------------------------------ pass 2: values
        ServerConfig server = buildServer(fixed.get("server"));
        Defaults defaults = buildDefaults(fixed.get("defaults"));
        LogConfig log = buildLog(fixed.get("log"));
        List<SourceConfig> built = new ArrayList<>();
        for (Section section : sources) {
            SourceConfig source = buildSource(section, defaults);
            if (source != null) {
                built.add(source);
            }
        }
        if (sources.isEmpty()) {
            problem(0, "no sources configured; add at least one [source:<name>] section with a 'path'");
        } else if (sources.size() > Config.MAX_SOURCES) {
            problem(sources.get(Config.MAX_SOURCES).line,
                    "too many sources (" + sources.size() + "); the maximum is " + Config.MAX_SOURCES);
        }
        if (!problems.isEmpty()) {
            List<ConfigException.Problem> sorted = new ArrayList<>(problems);
            sorted.sort(Comparator.comparingInt(ConfigException.Problem::line));
            throw new ConfigException(sorted);
        }
        return new Config(file == null ? null : file.toAbsolutePath().normalize(), server, defaults, log, built);
    }

    private Section sectionHeader(String line, int no, Map<String, Section> fixed, List<Section> sources,
                                  Map<String, Section> sourcesByName, Section ignored) {
        if (!line.endsWith("]") || line.length() < 2) {
            problem(no, "malformed section header '" + shorten(line) + "' (expected '[name]')");
            return ignored;
        }
        String inner = line.substring(1, line.length() - 1).strip();
        String lower = inner.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "server":
            case "defaults":
            case "log": {
                Section existing = fixed.get(lower);
                if (existing != null) {
                    problem(no, "duplicate section [" + lower + "] (first defined on line " + existing.line + ")");
                    return ignored;
                }
                Section section = new Section(lower, null, no);
                fixed.put(lower, section);
                return section;
            }
            default:
                break;
        }
        if (lower.startsWith("source:")) {
            String name = inner.substring("source:".length()).strip();
            if (!SourceConfig.NAME.matcher(name).matches()) {
                problem(no, "invalid source name '" + name
                        + "' (1-64 characters: letters, digits, '.', '_' or '-', starting with a letter or digit)");
                return ignored;
            }
            if (name.contains("..")) {
                problem(no, "invalid source name '" + name + "' (must not contain '..')");
                return ignored;
            }
            Section existing = sourcesByName.get(name);
            if (existing != null) {
                problem(no, "duplicate source name '" + name + "' (first defined on line " + existing.line + ")");
                return ignored;
            }
            Section section = new Section("source", name, no);
            sourcesByName.put(name, section);
            sources.add(section);
            return section;
        }
        problem(no, "unknown section [" + inner + "] (expected [server], [defaults], [log] or [source:<name>])");
        return ignored;
    }

    private static boolean allowed(String kind, String key) {
        switch (kind) {
            case "server":
                return SERVER_KEYS.contains(key);
            case "defaults":
                return DEFAULT_KEYS.contains(key);
            case "log":
                return LOG_KEYS.contains(key);
            case "source":
                return DEFAULT_KEYS.contains(key) || SOURCE_ONLY_KEYS.contains(key);
            default:
                return false;
        }
    }

    /** Expands {@code ${NAME}}, {@code ${NAME:-fallback}} and {@code $$}. Returns {@code null} after a problem. */
    private String expand(String value, int no) {
        if (value.indexOf('$') < 0) {
            return value;
        }
        StringBuilder sb = new StringBuilder(value.length() + 16);
        int i = 0;
        while (i < value.length()) {
            char c = value.charAt(i);
            if (c != '$' || i + 1 >= value.length()) {
                sb.append(c);
                i++;
                continue;
            }
            char next = value.charAt(i + 1);
            if (next == '$') {
                sb.append('$');
                i += 2;
            } else if (next == '{') {
                int close = value.indexOf('}', i + 2);
                if (close < 0) {
                    problem(no, "unclosed '${' in value");
                    return null;
                }
                String inner = value.substring(i + 2, close);
                String name = inner;
                String fallback = null;
                int sep = inner.indexOf(":-");
                if (sep >= 0) {
                    name = inner.substring(0, sep);
                    fallback = inner.substring(sep + 2);
                }
                if (!VARIABLE_NAME.matcher(name).matches()) {
                    problem(no, "invalid variable name '" + name + "' in '${" + inner + "}'");
                    return null;
                }
                String resolved = env.apply(name);
                if (resolved == null) {
                    resolved = properties.apply(name);
                }
                if (fallback != null && (resolved == null || resolved.isEmpty())) {
                    resolved = fallback;
                }
                if (resolved == null) {
                    problem(no, "variable '" + name + "' is not set (set it, or write ${" + name + ":-default})");
                    return null;
                }
                sb.append(resolved);
                i = close + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ pass 2 helpers

    private ServerConfig buildServer(Section s) {
        ServerConfig d = ServerConfig.DEFAULT;
        if (s == null) {
            return d;
        }
        String host = text(s, "host", d.host());
        if (host.chars().anyMatch(Character::isWhitespace)) {
            problem(s.entries.get("host").line(), "host: '" + host + "' must not contain spaces");
        }
        int port = integer(s, "port", d.port(), 0, 65535);
        String token = text(s, "token", null);
        String tokenProblem = token == null ? null : ServerConfig.tokenProblem(token);
        if (tokenProblem != null) {
            problem(s.entries.get("token").line(), "token: " + tokenProblem);
        }
        boolean anonymous = bool(s, "allow-anonymous", d.allowAnonymous());
        boolean dashboard = bool(s, "dashboard", d.dashboard());
        String cors = text(s, "cors-origin", null);
        if (cors != null && token == null) {
            problem(s.entries.get("cors-origin").line(), "cors-origin needs a token: without one any website"
                    + " could read the logs through the visitor's browser");
        }
        return new ServerConfig(host, port, token, anonymous, dashboard, cors);
    }

    private Defaults buildDefaults(Section s) {
        Defaults d = Defaults.DEFAULT;
        return s == null ? d : merged(s, d);
    }

    /** Values of {@code s} over {@code base}; also used for sources. */
    private Defaults merged(Section s, Defaults base) {
        int lines = integer(s, "lines", base.lines(), Defaults.MIN_LINES, Defaults.MAX_LINES);
        Duration interval = interval(s, base.interval());
        Charset charset = charset(s, base.charset());
        int maxLine = integer(s, "max-line-length", base.maxLineLength(),
                Defaults.MIN_LINE_LENGTH, Defaults.MAX_LINE_LENGTH);
        long scan = size(s, "max-scan-bytes", base.maxScanBytes(), Defaults.MIN_SCAN_BYTES, Defaults.MAX_SCAN_BYTES);
        Match match = match(s, base.match());
        int files = integer(s, "max-files", base.maxFiles(), Defaults.MIN_FILES, Defaults.MAX_FILES);
        boolean follow = bool(s, "follow-symlinks", base.followSymlinks());
        return new Defaults(lines, interval, charset, maxLine, scan, match, files, follow);
    }

    private LogConfig buildLog(Section s) {
        LogConfig d = LogConfig.DEFAULT;
        if (s == null) {
            return d;
        }
        Log.Level level = d.level();
        Entry levelEntry = entry(s, "level");
        if (levelEntry != null) {
            String v = levelEntry.value().toLowerCase(Locale.ROOT);
            if (Set.of("debug", "info", "warn", "error").contains(v)) {
                level = Log.Level.parse(v, Log.Level.INFO);
            } else {
                problem(levelEntry.line(), "level: '" + levelEntry.value() + "' must be debug, info, warn or error");
            }
        }
        Path logFile = null;
        Entry fileEntry = entry(s, "file");
        if (fileEntry != null) {
            try {
                logFile = baseDir.resolve(Path.of(expandHome(fileEntry.value()))).normalize();
            } catch (InvalidPathException e) {
                problem(fileEntry.line(), "file: invalid path '" + fileEntry.value() + "'");
            }
        }
        long maxSize = size(s, "max-size", d.maxSize(), 1024, Long.MAX_VALUE);
        int keep = integer(s, "keep", d.keep(), 0, 20);
        return new LogConfig(level, logFile, maxSize, keep);
    }

    private SourceConfig buildSource(Section s, Defaults defaults) {
        int before = problems.size();
        Entry pathEntry = entry(s, "path");
        String path = null;
        if (pathEntry == null) {
            Entry failed = s.entries.get("path");
            if (failed == null || failed.value() != null) {
                problem(s.line, s.title() + " needs a 'path'");
            }
        } else {
            path = expandHome(pathEntry.value());
            validatePath(path, pathEntry.line());
        }
        String label = text(s, "label", s.name);
        Defaults values = merged(s, defaults);
        Pattern include = regex(s, "include");
        Pattern exclude = regex(s, "exclude");
        if (problems.size() > before || path == null) {
            return null;
        }
        return new SourceConfig(s.name, label, path, baseDir, values.lines(), values.interval(), values.charset(),
                values.maxLineLength(), values.maxScanBytes(), values.match(), values.maxFiles(), include, exclude,
                values.followSymlinks());
    }

    private void validatePath(String path, int no) {
        if (Glob.isGlob(path)) {
            try {
                Glob.compile(path);
            } catch (IllegalArgumentException e) {
                problem(no, "path: invalid glob '" + path + "': " + e.getMessage());
            }
        } else {
            try {
                Path.of(path);
            } catch (InvalidPathException e) {
                problem(no, "path: invalid path '" + path + "': " + e.getReason());
            }
        }
    }

    private String expandHome(String value) {
        if (value.equals("~")) {
            return home.toString();
        }
        if (value.startsWith("~/") || value.startsWith("~\\")) {
            String rest = value.substring(2);
            return home.toString() + (rest.isEmpty() ? "" : home.getFileSystem().getSeparator() + rest);
        }
        return value;
    }

    private static Entry entry(Section s, String key) {
        Entry e = s.entries.get(key);
        return e == null || e.value() == null || e.value().isEmpty() ? null : e;
    }

    private static String text(Section s, String key, String fallback) {
        Entry e = entry(s, key);
        return e == null ? fallback : e.value();
    }

    private int integer(Section s, String key, int fallback, int min, int max) {
        Entry e = entry(s, key);
        if (e == null) {
            return fallback;
        }
        try {
            return Values.parseInt(e.value(), min, max);
        } catch (IllegalArgumentException ex) {
            problem(e.line(), key + ": " + ex.getMessage());
            return fallback;
        }
    }

    private boolean bool(Section s, String key, boolean fallback) {
        Entry e = entry(s, key);
        if (e == null) {
            return fallback;
        }
        try {
            return Values.parseBool(e.value());
        } catch (IllegalArgumentException ex) {
            problem(e.line(), key + ": " + ex.getMessage());
            return fallback;
        }
    }

    private long size(Section s, String key, long fallback, long min, long max) {
        Entry e = entry(s, key);
        if (e == null) {
            return fallback;
        }
        try {
            long v = Values.parseSize(e.value());
            if (v < min || v > max) {
                problem(e.line(), key + ": '" + e.value() + "' is out of range (at least "
                        + Values.formatSize(min) + (max == Long.MAX_VALUE ? "" : ", at most " + Values.formatSize(max))
                        + ")");
                return fallback;
            }
            return v;
        } catch (IllegalArgumentException ex) {
            problem(e.line(), key + ": " + ex.getMessage());
            return fallback;
        }
    }

    private Duration interval(Section s, Duration fallback) {
        Entry e = entry(s, "interval");
        if (e == null) {
            return fallback;
        }
        try {
            return Values.parseInterval(e.value());
        } catch (IllegalArgumentException ex) {
            problem(e.line(), "interval: " + ex.getMessage());
            return fallback;
        }
    }

    private Charset charset(Section s, Charset fallback) {
        Entry e = entry(s, "charset");
        if (e == null) {
            return fallback;
        }
        try {
            return Charset.forName(e.value());
        } catch (IllegalCharsetNameException | UnsupportedCharsetException ex) {
            problem(e.line(), "charset: '" + e.value() + "' is not supported by this Java runtime");
            return fallback;
        }
    }

    private Match match(Section s, Match fallback) {
        Entry e = entry(s, "match");
        if (e == null) {
            return fallback;
        }
        try {
            return Match.parse(e.value());
        } catch (IllegalArgumentException ex) {
            problem(e.line(), "match: " + ex.getMessage());
            return fallback;
        }
    }

    private Pattern regex(Section s, String key) {
        Entry e = entry(s, key);
        if (e == null) {
            return null;
        }
        try {
            return Pattern.compile(e.value());
        } catch (PatternSyntaxException ex) {
            problem(e.line(), key + ": invalid regular expression: " + ex.getDescription());
            return null;
        }
    }

    private void problem(int line, String message) {
        problems.add(new ConfigException.Problem(fileName, line, message));
    }

    private static String shorten(String text) {
        return text.length() > 60 ? text.substring(0, 57) + "..." : text;
    }
}
