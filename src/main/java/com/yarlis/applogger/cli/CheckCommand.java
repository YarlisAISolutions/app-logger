/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigException;
import com.yarlis.applogger.config.Match;
import com.yarlis.applogger.config.ServerConfig;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.config.Values;
import com.yarlis.applogger.tail.PathResolver;
import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** {@code applogger check}: validate, resolve paths, print a table. */
final class CheckCommand {

    private CheckCommand() {
    }

    static int run(List<String> rawArgs, PrintStream out, PrintStream err) throws Exception {
        Args args = Args.parse(rawArgs, Set.of("config"), Set.of(), Set.of());
        if (!args.positionals().isEmpty()) {
            throw new UsageException("unexpected argument '" + args.positionals().get(0) + "'");
        }
        Config config = Main.loadConfig(args.value("config"));
        ServerConfig server = config.server();
        boolean loopback;
        try {
            loopback = InetAddress.getByName(server.host()).isLoopbackAddress();
        } catch (UnknownHostException e) {
            throw new ConfigException(List.of(new ConfigException.Problem(String.valueOf(config.file()), 0,
                    "host: cannot resolve '" + server.host() + "'")));
        }
        if (!loopback && !server.authRequired() && !server.allowAnonymous()) {
            throw new ConfigException(List.of(new ConfigException.Problem(String.valueOf(config.file()), 0,
                    "host " + server.host() + " is reachable from other machines but no token is set;"
                            + " set [server] token or allow-anonymous = true")));
        }

        out.println("Config:  " + config.file());
        String host = server.host().contains(":") ? "[" + server.host() + "]" : server.host();
        String access;
        if (server.authRequired()) {
            access = "token required";
        } else if (loopback && server.corsOrigin() == null) {
            access = "no token, this machine only";
        } else {
            access = "no token, ANONYMOUS ACCESS";
        }
        if (server.corsOrigin() != null) {
            access += ", browsers on " + server.corsOrigin() + " may call the API";
        }
        out.println("Server:  http://" + host + ":" + server.port() + "/  (" + access + ")");
        out.println();

        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] {"SOURCE", "FILE", "STATUS", "SIZE", "LINES", "INTERVAL"});
        int missing = 0;
        List<String> following = new ArrayList<>();
        for (SourceConfig source : config.sources()) {
            if (source.followSymlinks()) {
                following.add(source.name());
            }
            String lines = Integer.toString(source.lines());
            String interval = Values.formatDuration(source.interval());
            List<Path> files;
            try {
                files = PathResolver.resolve(source.path(), source.baseDir(), source.match() == Match.ALL,
                        source.maxFiles(), Platform.isWindows(), source.followSymlinks());
            } catch (IOException | RuntimeException e) {
                String why = e.getClass() == IOException.class && e.getMessage() != null ? e.getMessage()
                        : Log.describe(e);
                rows.add(new String[] {source.name(), source.path(), "error: " + why, "-", lines, interval});
                continue;
            }
            if (files.isEmpty()) {
                missing++;
                rows.add(new String[] {source.name(), source.path(), "missing", "-", lines, interval});
                continue;
            }
            for (Path file : files) {
                String status = Files.isReadable(file) ? "ok" : "unreadable";
                String size;
                try {
                    size = Values.formatSize(Files.size(file));
                } catch (IOException e) {
                    size = "-";
                }
                rows.add(new String[] {source.name(), file.toString(), status, size, lines, interval});
            }
        }
        printTable(out, rows);
        if (!following.isEmpty()) {
            out.println();
            out.println("follow-symlinks = true (symbolic links are tailed) for: " + String.join(", ", following));
        }
        out.println();
        int count = config.sources().size();
        out.println("Configuration OK: " + count + " source" + (count == 1 ? "" : "s")
                + (missing > 0 ? ", " + missing + " without a matching file yet (they are re-checked on every scan)"
                : ""));
        return Main.OK;
    }

    private static void printTable(PrintStream out, List<String[]> rows) {
        int columns = rows.get(0).length;
        int[] widths = new int[columns];
        for (String[] row : rows) {
            for (int c = 0; c < columns; c++) {
                widths[c] = Math.max(widths[c], row[c].length());
            }
        }
        for (String[] row : rows) {
            StringBuilder sb = new StringBuilder();
            for (int c = 0; c < columns; c++) {
                sb.append(row[c]);
                if (c < columns - 1) {
                    sb.append(" ".repeat(widths[c] - row[c].length() + 2));
                }
            }
            out.println(sb.toString().stripTrailing());
        }
    }
}
