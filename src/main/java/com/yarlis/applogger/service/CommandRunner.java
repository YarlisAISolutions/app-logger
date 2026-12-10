/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.time.Duration;
import java.util.List;

/**
 * Runs an external program and captures its output. Every interaction with the
 * operating system's service manager goes through this interface, so it can be
 * replaced by a fake in tests.
 */
public interface CommandRunner {

    /** Default time limit for one command. */
    Duration DEFAULT_TIMEOUT = Duration.ofSeconds(90);

    /**
     * Result of one command.
     *
     * @param exitCode process exit code; 127 if the program could not be started, -1 on timeout
     * @param output   standard output and standard error, merged
     * @param timedOut whether the process was killed because it exceeded the timeout
     */
    record Result(int exitCode, String output, boolean timedOut) {

        public Result {
            output = output == null ? "" : output;
        }

        public static Result ok(String output) {
            return new Result(0, output, false);
        }

        public static Result failed(int exitCode, String output) {
            return new Result(exitCode, output, false);
        }

        public boolean ok() {
            return exitCode == 0 && !timedOut;
        }
    }

    /**
     * Runs {@code command} (program followed by arguments, no shell involved) with
     * standard input closed. Never throws for a failing or missing program: the
     * problem is reported in the result.
     */
    Result run(List<String> command, Duration timeout);

    default Result run(List<String> command) {
        return run(command, DEFAULT_TIMEOUT);
    }
}
