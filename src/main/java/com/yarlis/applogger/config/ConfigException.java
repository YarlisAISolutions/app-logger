/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import java.util.ArrayList;
import java.util.List;

/**
 * One or more configuration problems. Each problem renders as
 * {@code file:line: message} (or {@code file: message} without a line).
 */
public final class ConfigException extends Exception {

    private static final long serialVersionUID = 1L;

    /** A single problem. {@code line} is 1-based; {@code 0} means "no particular line". */
    public record Problem(String file, int line, String message) {
        @Override
        public String toString() {
            String where = file == null || file.isEmpty() ? "config" : file;
            return line > 0 ? where + ":" + line + ": " + message : where + ": " + message;
        }
    }

    private final transient List<Problem> problems;

    public ConfigException(List<Problem> problems) {
        super(render(problems));
        this.problems = List.copyOf(problems);
    }

    /** A problem that is not tied to a file, for example from command-line options. */
    public ConfigException(String message) {
        super(message);
        this.problems = List.of(new Problem(null, 0, message));
    }

    public List<Problem> problems() {
        return problems == null ? List.of() : problems;
    }

    private static String render(List<Problem> problems) {
        List<String> lines = new ArrayList<>();
        for (Problem problem : problems) {
            lines.add(problem.toString());
        }
        return String.join(System.lineSeparator(), lines);
    }
}
