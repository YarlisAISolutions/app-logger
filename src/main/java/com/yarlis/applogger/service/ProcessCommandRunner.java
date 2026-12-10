/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** {@link CommandRunner} backed by {@link ProcessBuilder}. */
public final class ProcessCommandRunner implements CommandRunner {

    /** Output beyond this many bytes is discarded (the process is still drained). */
    static final int MAX_OUTPUT = 1024 * 1024;

    @Override
    public Result run(List<String> command, Duration timeout) {
        if (command == null || command.isEmpty()) {
            return Result.failed(127, "no command given");
        }
        Duration limit = timeout == null ? DEFAULT_TIMEOUT : timeout;
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        Process process;
        try {
            process = builder.start();
        } catch (IOException | RuntimeException e) {
            return Result.failed(127, "cannot run '" + command.get(0) + "': " + Log.describe(e));
        }
        try {
            process.getOutputStream().close();   // stdin: nothing to read, never block on it
        } catch (IOException ignored) {
            // the process may already have exited
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> drain(process.getInputStream(), buffer), "command-output");
        reader.setDaemon(true);
        reader.start();
        boolean finished;
        try {
            finished = process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            kill(process);
            return new Result(-1, text(buffer) + "\n(interrupted)", true);
        }
        if (!finished) {
            kill(process);
            joinQuietly(reader);
            return new Result(-1, text(buffer), true);
        }
        joinQuietly(reader);
        return new Result(process.exitValue(), text(buffer), false);
    }

    private static void drain(InputStream in, ByteArrayOutputStream buffer) {
        byte[] chunk = new byte[8192];
        try (in) {
            int n;
            while ((n = in.read(chunk)) >= 0) {
                synchronized (buffer) {
                    int room = MAX_OUTPUT - buffer.size();
                    if (room > 0) {
                        buffer.write(chunk, 0, Math.min(n, room));
                    }
                }
            }
        } catch (IOException ignored) {
            // stream closed because the process was killed
        }
    }

    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void joinQuietly(Thread thread) {
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String text(ByteArrayOutputStream buffer) {
        byte[] bytes;
        synchronized (buffer) {
            bytes = buffer.toByteArray();
        }
        return new String(bytes, outputCharset());
    }

    /** Console programs write in the platform's native encoding. */
    static Charset outputCharset() {
        String name = System.getProperty("native.encoding");
        try {
            if (name != null && !name.isBlank()) {
                return Charset.forName(name);
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return Charset.defaultCharset();
    }
}
