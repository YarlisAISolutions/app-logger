/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds the config file for a service install using the lookup order of SPEC section 3,
 * and peeks at its {@code [server]} address for status hints. Deliberately small
 * and independent of the config package: the service only needs a file name.
 */
final class ConfigLookup {

    static final String FILE_NAME = "applogger.conf";

    private ConfigLookup() {
    }

    /** Candidate locations in lookup order (without {@code --config}) for user scope. */
    static List<Path> candidates(ServiceContext ctx) {
        return candidates(ctx, Scope.USER);
    }

    /**
     * Candidate locations in lookup order (without {@code --config}). A system service
     * runs as root, so it never picks up {@code ./applogger.conf} or the user config
     * directory: only {@code APPLOGGER_CONFIG}, the system config directory and the
     * release's {@code conf/} directory.
     */
    static List<Path> candidates(ServiceContext ctx, Scope scope) {
        List<Path> list = new ArrayList<>();
        String env = ctx.env("APPLOGGER_CONFIG");
        if (env != null) {
            list.add(resolve(ctx, env.trim()));
        }
        if (scope != Scope.SYSTEM) {
            list.add(ctx.cwd.resolve(FILE_NAME));
            list.add(ctx.dirs().userConfig().resolve(FILE_NAME));
        }
        list.add(ctx.dirs().systemConfig().resolve(FILE_NAME));
        if (ctx.appHome != null) {
            list.add(ctx.appHome.resolve("conf").resolve(FILE_NAME));
        }
        return list;
    }

    /**
     * The absolute config file: {@code explicit} if given (it must exist), else the
     * first candidate that exists, else {@code null}.
     */
    static Path find(ServiceContext ctx, String explicit) throws ServiceException {
        return find(ctx, explicit, Scope.USER);
    }

    /** {@link #find(ServiceContext, String)} with the candidates allowed for {@code scope}. */
    static Path find(ServiceContext ctx, String explicit, Scope scope) throws ServiceException {
        if (explicit != null) {
            Path path = resolve(ctx, explicit);
            if (!exists(ctx, path)) {
                throw ServiceException.usage("Config file not found: " + path
                        + "\nCreate one with 'applogger init --config " + Text.sh(path.toString())
                        + "' (or 'applogger setup'), then run the command again.");
            }
            return path;
        }
        // APPLOGGER_CONFIG names the file as firmly as --config does (same rule as run/check/tail):
        // a missing file is an error, never a silent fall-through to another config.
        String env = ctx.env("APPLOGGER_CONFIG");
        if (env != null && !env.isBlank()) {
            Path path = resolve(ctx, env.trim());
            if (!exists(ctx, path)) {
                throw ServiceException.usage("Config file not found: " + path
                        + " (from the APPLOGGER_CONFIG environment variable)");
            }
            return path;
        }
        for (Path candidate : candidates(ctx, scope)) {
            if (exists(ctx, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** Like {@link #find} but a missing file is a usage error listing where we looked. */
    static Path require(ServiceContext ctx, String explicit) throws ServiceException {
        return require(ctx, explicit, Scope.USER);
    }

    static Path require(ServiceContext ctx, String explicit, Scope scope) throws ServiceException {
        Path path = find(ctx, explicit, scope);
        if (path == null && scope == Scope.SYSTEM) {
            throw ServiceException.usage("No config file found for a system service. It only uses --config,"
                    + " APPLOGGER_CONFIG, " + ctx.dirs().systemConfig().resolve(FILE_NAME)
                    + (ctx.appHome != null ? " or " + ctx.appHome.resolve("conf").resolve(FILE_NAME) : "")
                    + " - never ./applogger.conf or your user config, because the service runs as "
                    + (ctx.os == com.yarlis.applogger.util.Platform.OS.WINDOWS ? "LocalSystem" : "root") + "."
                    + "\nPut the config in " + ctx.dirs().systemConfig() + " (owned by "
                    + (ctx.os == com.yarlis.applogger.util.Platform.OS.WINDOWS ? "Administrators" : "root")
                    + ") or pass --config FILE.");
        }
        if (path == null) {
            StringBuilder sb = new StringBuilder("No config file found. A service needs one; looked for:");
            for (Path candidate : candidates(ctx)) {
                sb.append("\n  ").append(candidate);
            }
            sb.append("\nPass --config FILE, or create one with 'applogger init' or 'applogger setup'.");
            throw ServiceException.usage(sb.toString());
        }
        return path;
    }

    /**
     * Goes through the context so that tests, which redirect the machine-wide locations,
     * never see a real {@code /etc/applogger/applogger.conf} of the machine they run on.
     */
    private static boolean exists(ServiceContext ctx, Path path) {
        return ctx.isRegularFile(path);
    }

    private static Path resolve(ServiceContext ctx, String text) {
        String value = text;
        if (value.equals("~") || value.startsWith("~/") || value.startsWith("~\\")) {
            value = ctx.home + value.substring(1);
        }
        Path path = Path.of(value);
        return (path.isAbsolute() ? path : ctx.cwd.resolve(path)).normalize();
    }

    /**
     * Best-effort {@code http://host:port} from the {@code [server]} section; falls back
     * to {@code http://127.0.0.1:8765} for anything it does not understand.
     */
    static String serverUrl(Path config) {
        String host = "127.0.0.1";
        String port = "8765";
        if (config != null) {
            try {
                String section = "";
                for (String raw : Files.readAllLines(config, StandardCharsets.UTF_8)) {
                    String line = raw.strip();
                    if (line.startsWith("\uFEFF")) {
                        line = line.substring(1).strip();
                    }
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                        continue;
                    }
                    if (line.startsWith("[") && line.endsWith("]")) {
                        section = line.substring(1, line.length() - 1).strip().toLowerCase(Locale.ROOT);
                        continue;
                    }
                    int eq = line.indexOf('=');
                    if (!"server".equals(section) || eq < 0) {
                        continue;
                    }
                    String key = line.substring(0, eq).strip().toLowerCase(Locale.ROOT);
                    String value = line.substring(eq + 1).strip();
                    if (key.equals("port") && value.matches("\\d{1,5}") && !value.equals("0")) {
                        port = value;
                    } else if (key.equals("host") && !value.isEmpty() && !value.contains("$")) {
                        host = value;
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // a hint only
            }
        }
        if (host.equals("0.0.0.0") || host.equals("::") || host.equals("[::]")) {
            host = "127.0.0.1";
        } else if (host.contains(":") && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        return "http://" + host + ":" + port;
    }
}
