/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.config.AdHocConfig;
import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.Defaults;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.config.Values;
import com.yarlis.applogger.scan.FileSnapshot;
import com.yarlis.applogger.scan.Scanner;
import com.yarlis.applogger.scan.SourceSnapshot;
import com.yarlis.applogger.util.ControlChars;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** {@code applogger tail}: print the last lines once. */
final class TailCommand {

    private TailCommand() {
    }

    static int run(List<String> rawArgs, PrintStream out, PrintStream err) throws Exception {
        Args args = Args.parse(rawArgs, Set.of("config", "file", "lines"), Set.of(), Set.of());
        List<String> names = args.positionals();
        SourceConfig source;
        if (args.has("file")) {
            if (!names.isEmpty() || args.has("config")) {
                throw new UsageException("use either a source name or --file, not both");
            }
            Config config = AdHocConfig.build(List.of(args.value("file")), args.value("lines"), null, null, null,
                    null, Path.of("").toAbsolutePath());
            source = config.sources().get(0);
        } else {
            if (names.size() != 1) {
                throw new UsageException(names.isEmpty() ? "name a source or use --file PATH"
                        : "only one source name is allowed");
            }
            Config config = Main.loadConfig(args.value("config"));
            String name = names.get(0);
            source = config.source(name).orElse(null);
            if (source == null) {
                StringBuilder known = new StringBuilder();
                for (SourceConfig s : config.sources()) {
                    known.append(known.length() == 0 ? "" : ", ").append(s.name());
                }
                throw new UsageException("unknown source '" + name + "' (configured: " + known + ")");
            }
            if (args.value("lines") != null) {
                try {
                    source = source.withLines(Values.parseInt(args.value("lines"), Defaults.MIN_LINES,
                            Defaults.MAX_LINES));
                } catch (IllegalArgumentException e) {
                    throw new UsageException("--lines: " + e.getMessage());
                }
            }
        }
        SourceSnapshot snapshot = Scanner.scan(source, null);
        switch (snapshot.status()) {
            case MISSING:
                err.println("applogger: no file matches " + source.path());
                return Main.FAILURE;
            case ERROR:
                err.println("applogger: " + snapshot.error());
                return Main.FAILURE;
            default:
                break;
        }
        boolean headers = snapshot.files().size() > 1;
        boolean first = true;
        for (FileSnapshot file : snapshot.files()) {
            if (headers) {
                if (!first) {
                    out.println();
                }
                out.println("==> " + ControlChars.replace(file.file()) + " <==");
            }
            first = false;
            if (file.error() != null) {
                err.println("applogger: " + file.file() + ": " + file.error());
            }
            for (String line : file.lines()) {
                out.println(ControlChars.replace(line));   // no terminal escape sequences from log content
            }
            if (file.truncated()) {
                err.println("applogger: " + file.file() + ": fewer lines than requested within max-scan-bytes");
            }
        }
        out.flush();
        return Main.OK;
    }
}
