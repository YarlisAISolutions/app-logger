/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Records every command and answers from rules. A rule matches when the command's
 * text contains a fragment; PowerShell commands are matched on their decoded script.
 * The most recently added matching rule wins; without a match the answer is exit 0,
 * no output.
 */
final class FakeCommandRunner implements CommandRunner {

    private record Rule(String fragment, Result result) {
    }

    final List<List<String>> calls = new ArrayList<>();
    private final List<Rule> rules = new ArrayList<>();
    /** Called with each command before it is answered (e.g. to read a temp file it names). */
    Consumer<List<String>> observer;

    FakeCommandRunner on(String fragment, int exitCode, String output) {
        rules.add(new Rule(fragment, new Result(exitCode, output, false)));
        return this;
    }

    @Override
    public Result run(List<String> command, Duration timeout) {
        calls.add(List.copyOf(command));
        if (observer != null) {
            observer.accept(command);
        }
        String text = text(command);
        for (int i = rules.size() - 1; i >= 0; i--) {
            if (text.contains(rules.get(i).fragment())) {
                return rules.get(i).result();
            }
        }
        return Result.ok("");
    }

    /** {@code PS> <script>} for PowerShell, otherwise the arguments joined by spaces. */
    static String text(List<String> command) {
        String script = PowerShell.scriptOf(command);
        return script != null ? "PS> " + script : String.join(" ", command);
    }

    /** Every call as text. */
    List<String> lines() {
        List<String> lines = new ArrayList<>();
        for (List<String> call : calls) {
            lines.add(text(call));
        }
        return lines;
    }

    /** Calls whose text does not start with any of the given read-only prefixes. */
    List<String> mutating(String... readOnlyPrefixes) {
        List<String> lines = new ArrayList<>();
        outer:
        for (String line : lines()) {
            for (String prefix : readOnlyPrefixes) {
                if (line.startsWith(prefix)) {
                    continue outer;
                }
            }
            lines.add(line);
        }
        return lines;
    }

    String joined() {
        return String.join("\n", lines());
    }
}
