/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * App Logger's own diagnostic log. Deliberately tiny: one synchronized sink that
 * writes to stderr and, optionally, to a size-rotated file.
 *
 * <p>Line format: {@code 2026-12-09T23:40:00.123Z INFO  message}.
 */
public final class Log {

    /** Severity, lowest first. */
    public enum Level {
        DEBUG, INFO, WARN, ERROR;

        /** Parses a level name case-insensitively; returns {@code fallback} for null/blank/unknown. */
        public static Level parse(String text, Level fallback) {
            if (text == null || text.isBlank()) {
                return fallback;
            }
            try {
                return valueOf(text.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return fallback;
            }
        }
    }

    /** Default rotation threshold: 5 MiB. */
    public static final long DEFAULT_MAX_BYTES = 5L * 1024 * 1024;
    /** Default number of rotated files kept. */
    public static final int DEFAULT_KEEP = 3;

    private static final Object LOCK = new Object();

    private static volatile Level level = Level.INFO;
    private static boolean console = true;
    private static PrintStream consoleStream;   // null = System.err looked up at write time
    private static Path file;
    private static OutputStream out;
    private static long size;
    private static long maxBytes = DEFAULT_MAX_BYTES;
    private static int keep = DEFAULT_KEEP;
    private static boolean pinned;
    private static long rotateRetryAt;          // millis; after a failed rotation, when to try again

    private Log() {
    }

    /**
     * Applies the {@code [log]} configuration. If a file was pinned with
     * {@link #pinFile(Path)} (CLI {@code --log-file}), the {@code logFile}
     * argument is ignored and the pinned file stays in use.
     *
     * @param newLevel minimum level, {@code null} = INFO
     * @param logFile  file to append to, {@code null} = no file
     * @param maxSize  rotate when the file exceeds this many bytes ({@code <= 0} = default)
     * @param keepFiles number of rotated files to keep (0 = truncate instead of rotating)
     */
    public static void configure(Level newLevel, Path logFile, long maxSize, int keepFiles) {
        synchronized (LOCK) {
            level = newLevel == null ? Level.INFO : newLevel;
            maxBytes = maxSize > 0 ? maxSize : DEFAULT_MAX_BYTES;
            keep = Math.max(0, keepFiles);
            if (!pinned) {
                rotateRetryAt = 0;
                openFile(logFile);
            }
        }
    }

    /**
     * Sends the log to {@code logFile} and keeps it there even if {@link #configure}
     * is called later with a different file. Passing {@code null} removes the pin
     * and closes the file.
     */
    public static void pinFile(Path logFile) {
        synchronized (LOCK) {
            rotateRetryAt = 0;
            openFile(logFile);
            pinned = logFile != null && out != null;
        }
    }

    /** Sets the minimum level without touching the file sink. */
    public static void setLevel(Level newLevel) {
        level = newLevel == null ? Level.INFO : newLevel;
    }

    /** Enables or disables the stderr sink (enabled by default). */
    public static void setConsole(boolean enabled) {
        synchronized (LOCK) {
            console = enabled;
        }
    }

    /** Redirects the console sink (tests). {@code null} restores {@code System.err}. */
    public static void setConsoleStream(PrintStream stream) {
        synchronized (LOCK) {
            consoleStream = stream;
        }
    }

    /** The file currently being written, or {@code null}. */
    public static Path file() {
        synchronized (LOCK) {
            return out == null ? null : file;
        }
    }

    public static Level level() {
        return level;
    }

    public static boolean isDebug() {
        return level == Level.DEBUG;
    }

    public static void debug(String message) {
        write(Level.DEBUG, message, null);
    }

    public static void info(String message) {
        write(Level.INFO, message, null);
    }

    public static void warn(String message) {
        write(Level.WARN, message, null);
    }

    public static void warn(String message, Throwable error) {
        write(Level.WARN, message, error);
    }

    public static void error(String message) {
        write(Level.ERROR, message, null);
    }

    public static void error(String message, Throwable error) {
        write(Level.ERROR, message, error);
    }

    /** Flushes and closes the file sink. Safe to call more than once. */
    public static void close() {
        synchronized (LOCK) {
            closeFile();
            pinned = false;
            rotateRetryAt = 0;
        }
    }

    // ------------------------------------------------------------------ internals

    private static void write(Level lvl, String message, Throwable error) {
        if (lvl.ordinal() < level.ordinal()) {
            return;
        }
        StringBuilder sb = new StringBuilder(96);
        sb.append(Instant.now().truncatedTo(ChronoUnit.MILLIS)).append(' ');
        sb.append(lvl.name());
        if (lvl.name().length() < 5) {
            sb.append(' ');
        }
        sb.append(' ').append(message == null ? "" : message);
        if (error != null) {
            if (level == Level.DEBUG) {
                StringWriter trace = new StringWriter();
                error.printStackTrace(new PrintWriter(trace));
                sb.append(System.lineSeparator()).append(trace.toString().stripTrailing());
            } else {
                sb.append(" (").append(describe(error)).append(')');
            }
        }
        sb.append(System.lineSeparator());
        String line = sb.toString();

        synchronized (LOCK) {
            if (console) {
                PrintStream target = consoleStream != null ? consoleStream : System.err;
                target.print(line);
                target.flush();
            }
            if (out != null) {
                byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                try {
                    if (size > 0 && size + bytes.length > maxBytes
                            && System.currentTimeMillis() >= rotateRetryAt) {
                        rotateOrKeepWriting();
                    }
                    if (out != null) {
                        out.write(bytes);
                        out.flush();
                        size += bytes.length;
                    }
                } catch (IOException e) {
                    // The log must never take the application down.
                    closeFile();
                    System.err.println("applogger: log file disabled: " + describe(e));
                }
            }
        }
    }

    /** One-line description of a throwable including the root cause when it differs. */
    public static String describe(Throwable error) {
        if (error == null) {
            return "";
        }
        String text = error.getClass().getSimpleName()
                + (error.getMessage() == null ? "" : ": " + error.getMessage());
        Throwable root = error;
        int guard = 0;
        while (root.getCause() != null && root.getCause() != root && guard++ < 16) {
            root = root.getCause();
        }
        if (root != error) {
            text += "; caused by " + root.getClass().getSimpleName()
                    + (root.getMessage() == null ? "" : ": " + root.getMessage());
        }
        return text;
    }

    private static void openFile(Path logFile) {
        closeFile();
        if (logFile == null) {
            file = null;
            return;
        }
        try {
            Path absolute = logFile.toAbsolutePath().normalize();
            Path parent = absolute.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            out = Files.newOutputStream(absolute,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
            file = absolute;
            size = Files.size(absolute);
        } catch (IOException | RuntimeException e) {
            out = null;
            file = null;
            System.err.println("applogger: cannot open log file " + logFile + ": " + describe(e));
        }
    }

    private static void closeFile() {
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
                // nothing useful to do
            }
            out = null;
        }
        size = 0;
    }

    /**
     * Rotates; if that fails (on Windows another program may hold the file open, which
     * blocks the rename) keeps appending to the current file and retries a minute later.
     */
    private static void rotateOrKeepWriting() {
        Path current = file;
        try {
            rotate();
        } catch (IOException | RuntimeException e) {
            rotateRetryAt = System.currentTimeMillis() + 60_000;
            System.err.println("applogger: could not rotate " + current + " (" + describe(e)
                    + "); still writing to it, will retry");
            openFile(current);
        }
    }

    private static void rotate() throws IOException {
        Path current = file;
        closeFile();
        if (keep <= 0) {
            Files.deleteIfExists(current);
        } else {
            Files.deleteIfExists(sibling(current, keep));
            for (int i = keep - 1; i >= 1; i--) {
                Path from = sibling(current, i);
                if (Files.exists(from)) {
                    Files.move(from, sibling(current, i + 1), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            if (Files.exists(current)) {
                Files.move(current, sibling(current, 1), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        out = Files.newOutputStream(current,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        file = current;
        size = Files.size(current);
    }

    private static Path sibling(Path base, int index) {
        return base.resolveSibling(base.getFileName().toString() + "." + index);
    }
}
