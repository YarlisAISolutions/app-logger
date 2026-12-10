/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.config.ConfigLocator;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** {@code applogger init}: write the annotated example configuration. */
final class InitCommand {

    private InitCommand() {
    }

    static int run(List<String> rawArgs, PrintStream out, PrintStream err) throws UsageException, IOException {
        Args args = Args.parse(rawArgs, Set.of("config"), Set.of("force"), Set.of());
        if (!args.positionals().isEmpty()) {
            throw new UsageException("unexpected argument '" + args.positionals().get(0) + "'");
        }
        String explicit = args.value("config");
        Path target = Path.of(explicit != null ? explicit : ConfigLocator.FILE_NAME).toAbsolutePath().normalize();
        if (Files.exists(target) && !args.flag("force")) {
            err.println("applogger: " + target + " already exists; use --force to overwrite it");
            return Main.FAILURE;
        }
        if (Files.isDirectory(target)) {
            err.println("applogger: " + target + " is a directory");
            return Main.FAILURE;
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String text = ExampleConfig.text().replace("\n", System.lineSeparator());
        // Owner-only on POSIX: a token usually gets added to this file later.
        com.yarlis.applogger.util.PrivateFiles.write(target, text.getBytes(StandardCharsets.UTF_8));
        out.println("Wrote " + target);
        out.println("Next: edit the [source:...] sections, then run");
        out.println("  applogger check --config \"" + target + "\"");
        out.println("  applogger run --config \"" + target + "\"");
        return Main.OK;
    }
}
