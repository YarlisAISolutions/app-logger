/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class LogTest {

    private static String capture(Runnable code) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream stream = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        Log.setConsoleStream(stream);
        Log.setConsole(true);   // another test may have switched the console sink off
        try {
            code.run();
        } finally {
            Log.setConsoleStream(null);
            Log.close();
            Log.configure(Log.Level.INFO, null, 0, Log.DEFAULT_KEEP);
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    public void writesLevelAndMessage() {
        String text = capture(() -> {
            Log.configure(Log.Level.INFO, null, 0, 3);
            Log.debug("hidden");
            Log.info("hello");
            Log.warn("careful");
            Log.error("boom", new IllegalStateException("bad state"));
        });
        Assert.notContains(text, "hidden");
        Assert.contains(text, " INFO  hello");
        Assert.contains(text, " WARN  careful");
        Assert.contains(text, " ERROR boom (IllegalStateException: bad state)");
        Assert.isTrue(text.matches("(?s)\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z .*"),
                "line starts with an ISO-8601 UTC timestamp: " + text);
    }

    @Test
    public void parsesLevels() {
        Assert.eq(Log.Level.DEBUG, Log.Level.parse("debug", Log.Level.INFO));
        Assert.eq(Log.Level.ERROR, Log.Level.parse(" Error ", Log.Level.INFO));
        Assert.eq(Log.Level.INFO, Log.Level.parse("nonsense", Log.Level.INFO));
        Assert.eq(Log.Level.WARN, Log.Level.parse(null, Log.Level.WARN));
    }

    @Test
    public void writesToFileAndRotates() throws Exception {
        Path dir = Temp.dir();
        Path file = dir.resolve("logs").resolve("applogger.log");
        capture(() -> {
            Log.configure(Log.Level.INFO, file, 300, 2);
            for (int i = 0; i < 40; i++) {
                Log.info("message number " + i + " padding padding padding");
            }
        });
        Assert.isTrue(Files.isRegularFile(file), "current log exists");
        Assert.isTrue(Files.isRegularFile(dir.resolve("logs").resolve("applogger.log.1")), "first rotation exists");
        Assert.isTrue(Files.isRegularFile(dir.resolve("logs").resolve("applogger.log.2")), "second rotation exists");
        Assert.isFalse(Files.exists(dir.resolve("logs").resolve("applogger.log.3")), "only 2 rotations kept");
        Assert.isTrue(Files.size(file) <= 300, "current file within the limit");
        Assert.contains(Files.readString(file), "message number 39");
    }

    @Test
    public void pinnedFileSurvivesConfigure() throws Exception {
        Path dir = Temp.dir();
        Path pinned = dir.resolve("pinned.log");
        Path other = dir.resolve("other.log");
        capture(() -> {
            Log.pinFile(pinned);
            Log.configure(Log.Level.INFO, other, 0, 3);
            Log.info("goes to the pinned file");
            Assert.eq(pinned.toAbsolutePath().normalize(), Log.file());
        });
        Assert.contains(Files.readString(pinned), "goes to the pinned file");
        Assert.isFalse(Files.exists(other), "configured file must be ignored while pinned");
    }

    @Test
    public void failedRotationKeepsWritingToTheSameFile() throws Exception {
        Path dir = Temp.dir();
        Path file = dir.resolve("applogger.log");
        // A non-empty directory where the rotated file should go makes every rotation fail.
        Temp.file(dir.resolve("applogger.log.1"), "blocker.txt", "x");
        capture(() -> {
            Log.configure(Log.Level.INFO, file, 200, 1);
            for (int i = 0; i < 30; i++) {
                Log.info("line " + i + " padding padding padding padding");
            }
            Assert.eq(file.toAbsolutePath().normalize(), Log.file(), "file sink must stay enabled");
        });
        String text = Files.readString(file);
        Assert.contains(text, "line 0 ");
        Assert.contains(text, "line 29 ");
    }

    @Test
    public void describeIncludesRootCause() {
        Exception error = new RuntimeException("outer", new java.io.IOException("disk full"));
        Assert.eq("RuntimeException: outer; caused by IOException: disk full", Log.describe(error));
    }
}
