/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

/**
 * A service operation failed. The message is complete and user-facing: it says what
 * failed, includes the command output when there was a command, and says what to do next.
 */
public final class ServiceException extends Exception {

    private static final long serialVersionUID = 1L;

    /** Exit code for usage and configuration errors. */
    public static final int USAGE = 2;
    /** Exit code for runtime failures. */
    public static final int FAILURE = 1;

    private final int exitCode;

    public ServiceException(String message) {
        this(message, FAILURE);
    }

    public ServiceException(String message, int exitCode) {
        super(message);
        this.exitCode = exitCode;
    }

    /** A usage or configuration problem (exit code 2). */
    public static ServiceException usage(String message) {
        return new ServiceException(message, USAGE);
    }

    /** Process exit code to report for this failure. */
    public int exitCode() {
        return exitCode;
    }

    /**
     * Builds the message for a failed external command.
     *
     * @param what    what was being done, e.g. {@code "Enabling the systemd unit"}
     * @param command how the command is shown to the user
     * @param result  the command result
     * @param next    what the user should do next (may be empty)
     */
    public static ServiceException commandFailed(String what, String command,
                                                 CommandRunner.Result result, String next) {
        StringBuilder sb = new StringBuilder();
        sb.append(what).append(" failed");
        if (result.timedOut()) {
            sb.append(" (timed out)");
        } else {
            sb.append(" (exit code ").append(result.exitCode()).append(')');
        }
        sb.append(".\n  command: ").append(command);
        String output = result.output().strip();
        sb.append("\n  output:");
        if (output.isEmpty()) {
            sb.append(" (none)");
        } else {
            for (String line : output.split("\\R")) {
                sb.append("\n    ").append(line);
            }
        }
        if (next != null && !next.isBlank()) {
            sb.append('\n').append(next.strip());
        }
        return new ServiceException(sb.toString());
    }
}
