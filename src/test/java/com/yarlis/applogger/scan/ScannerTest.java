/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.scan;

import com.yarlis.applogger.config.Defaults;
import com.yarlis.applogger.config.Match;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Predicate;
import java.util.regex.Pattern;

public class ScannerTest {

    private final Path dir = Temp.dir();

    static SourceConfig source(String name, String path, Path baseDir, Duration interval, int lines) {
        Defaults d = new Defaults(lines, interval, StandardCharsets.UTF_8, 8192, 16L * 1024 * 1024, Match.NEWEST, 10);
        return SourceConfig.of(name, path, baseDir, d);
    }

    static SourceSnapshot await(Scanner scanner, String name, Predicate<SourceSnapshot> condition, String what)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        SourceSnapshot s = scanner.snapshot(name).orElseThrow();
        while (!condition.test(s)) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what + "; last snapshot " + s);
            }
            Thread.sleep(25);
            s = scanner.snapshot(name).orElseThrow();
        }
        return s;
    }

    private static boolean scanThreadsAlive() {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(t -> t.isAlive() && t.getName().startsWith("applogger-scan-"));
    }

    @Test
    public void pendingBeforeStartAndFirstScanIsImmediate() throws Exception {
        Temp.file(dir, "app.log", "one\ntwo\nthree\n");
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofHours(1), 2)))) {
            SourceSnapshot pending = scanner.snapshot("app").orElseThrow();
            Assert.eq(Status.PENDING, pending.status());
            Assert.isNull(pending.scannedAt(), "not scanned yet");
            Assert.eq(0, pending.fileCount());

            scanner.start();
            SourceSnapshot s = await(scanner, "app", x -> x.status() != Status.PENDING, "first scan");
            Assert.eq(Status.OK, s.status());
            Assert.isNull(s.error(), "no error");
            Assert.eq(List.of("two", "three"), s.files().get(0).lines());
            Assert.eq(dir.resolve("app.log").toString(), s.files().get(0).file());
            Assert.eq(14L, s.files().get(0).size());
            Assert.notNull(s.files().get(0).modifiedAt(), "modifiedAt");
            Assert.eq(2, s.lineCount());
            Assert.eq(1, s.fileCount());
            Assert.eq(3_600_000L, s.intervalMs());
            Assert.eq(2, s.linesRequested());
            Assert.notNull(s.scannedAt(), "scannedAt");
            Assert.notNull(s.nextScanAt(), "nextScanAt");
            long gap = Duration.between(s.scannedAt(), s.nextScanAt()).toMillis();
            Assert.isTrue(gap >= 3_599_000 && gap <= 3_610_000, "next scan an interval later: " + gap);
        }
    }

    @Test
    public void snapshotsKeepConfigOrder() throws Exception {
        try (Scanner scanner = new Scanner(List.of(
                source("zeta", "z.log", dir, Duration.ofHours(1), 5),
                source("alpha", "a.log", dir, Duration.ofHours(1), 5),
                source("mid", "m.log", dir, Duration.ofHours(1), 5)))) {
            Assert.eq(List.of("zeta", "alpha", "mid"), scanner.snapshots().stream().map(SourceSnapshot::name).toList());
            Assert.isTrue(scanner.snapshot("nope").isEmpty(), "unknown source");
            Assert.throwsType(NoSuchElementException.class, () -> scanner.refresh("nope"));
        }
        Assert.throwsType(IllegalArgumentException.class, () -> new Scanner(List.of(
                source("x", "a", dir, Duration.ofHours(1), 1), source("x", "b", dir, Duration.ofHours(1), 1))));
    }

    @Test
    public void appendedLinesAppearAfterTheInterval() throws Exception {
        Path log = Temp.file(dir, "app.log", "first\n");
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            await(scanner, "app", s -> s.lineCount() == 1, "first line");
            Temp.append(log, "second\n");
            SourceSnapshot s = await(scanner, "app", x -> x.lineCount() == 2, "appended line");
            Assert.eq(List.of("first", "second"), s.files().get(0).lines());
        }
    }

    @Test
    public void rotationByReplacingTheFile() throws Exception {
        Path log = Temp.file(dir, "app.log", "old 1\nold 2\n");
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            await(scanner, "app", s -> s.lineCount() == 2, "initial lines");
            Files.move(log, dir.resolve("app.log.1"));
            Temp.file(dir, "app.log", "new 1\n");
            SourceSnapshot s = await(scanner, "app",
                    x -> x.lineCount() == 1 && x.files().get(0).lines().get(0).equals("new 1"), "rotated file");
            Assert.eq(Status.OK, s.status());
        }
    }

    @Test
    public void globFollowsTheNewestFile() throws Exception {
        Path older = Temp.file(dir, "app-1.log", "from one\n");
        Files.setLastModifiedTime(older, FileTime.fromMillis(System.currentTimeMillis() - 60_000));
        try (Scanner scanner = new Scanner(List.of(source("app", "app-*.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            await(scanner, "app", s -> s.lineCount() == 1, "first file");
            Temp.file(dir, "app-2.log", "from two\n");
            SourceSnapshot s = await(scanner, "app",
                    x -> x.fileCount() == 1 && x.files().get(0).file().endsWith("app-2.log"), "newer file");
            Assert.eq(List.of("from two"), s.files().get(0).lines());
        }
    }

    @Test
    public void truncationInPlace() throws Exception {
        Path log = Temp.file(dir, "app.log", "a long line number one\na long line number two\n");
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            await(scanner, "app", s -> s.lineCount() == 2, "initial");
            Files.write(log, "fresh\n".getBytes(StandardCharsets.UTF_8));   // copytruncate-style
            SourceSnapshot s = await(scanner, "app", x -> x.lineCount() == 1, "truncated file");
            Assert.eq(List.of("fresh"), s.files().get(0).lines());
        }
    }

    @Test
    public void missingThenAppearing() throws Exception {
        try (Scanner scanner = new Scanner(List.of(source("app", "later.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            SourceSnapshot missing = await(scanner, "app", s -> s.status() != Status.PENDING, "first scan");
            Assert.eq(Status.MISSING, missing.status());
            Assert.eq(0, missing.fileCount());
            Assert.isNull(missing.error(), "missing is not an error");
            Temp.file(dir, "later.log", "hello\n");
            SourceSnapshot ok = await(scanner, "app", s -> s.status() == Status.OK, "file to appear");
            Assert.eq(List.of("hello"), ok.files().get(0).lines());
        }
    }

    @Test
    public void errorStateAndRecovery() throws Exception {
        Files.createDirectories(dir.resolve("app.log"));
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            SourceSnapshot error = await(scanner, "app", s -> s.status() != Status.PENDING, "first scan");
            Assert.eq(Status.ERROR, error.status());
            Assert.contains(error.error(), "not a regular file");
            Files.delete(dir.resolve("app.log"));
            Temp.file(dir, "app.log", "fixed\n");
            await(scanner, "app", s -> s.status() == Status.OK, "recovery");
        }
    }

    @Test
    public void permissionDeniedIsAnError() throws Exception {
        Assume.that(!Platform.isWindows(), "POSIX permissions");
        Path log = Temp.file(dir, "secret.log", "x\n");
        Files.setPosixFilePermissions(log, PosixFilePermissions.fromString("---------"));
        try {
            Assume.that(!Files.isReadable(log), "running as a user that can read anything (root)");
            SourceSnapshot s = Scanner.scan(source("s", "secret.log", dir, Duration.ofMinutes(1), 5), null);
            Assert.eq(Status.ERROR, s.status());
            Assert.contains(s.error(), "permission denied");
            Assert.eq(1, s.fileCount());
            Assert.contains(s.files().get(0).error(), "permission denied");
        } finally {
            Files.setPosixFilePermissions(log, PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    public void refreshIsRateLimited() throws Exception {
        Path log = Temp.file(dir, "app.log", "one\n");
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofHours(1), 10)))) {
            SourceSnapshot first = scanner.refresh("app");
            Assert.eq(List.of("one"), first.files().get(0).lines());
            Temp.append(log, "two\n");
            SourceSnapshot second = scanner.refresh("app");
            Assert.isTrue(first == second, "within a second the existing snapshot is returned");
            Thread.sleep(1100);
            SourceSnapshot third = scanner.refresh("app");
            Assert.eq(List.of("one", "two"), third.files().get(0).lines());
            Assert.isTrue(scanner.snapshot("app").orElseThrow() == third, "refresh publishes");
        }
    }

    @Test
    public void matchAllReadsSeveralFilesNewestFirst() throws Exception {
        long now = System.currentTimeMillis();
        for (int i = 1; i <= 4; i++) {
            Path f = Temp.file(dir, "part-" + i + ".log", "line from " + i + "\n");
            Files.setLastModifiedTime(f, FileTime.fromMillis(now - (10 - i) * 1000L));
        }
        Defaults d = new Defaults(5, Duration.ofMinutes(1), StandardCharsets.UTF_8, 8192, 1 << 20, Match.ALL, 3);
        SourceConfig all = new SourceConfig("parts", "Parts", "part-*.log", dir, 5, d.interval(), d.charset(),
                d.maxLineLength(), d.maxScanBytes(), Match.ALL, 3, Pattern.compile("line"), null);
        SourceSnapshot s = Scanner.scan(all, null);
        Assert.eq(Status.OK, s.status());
        Assert.eq(3, s.fileCount());
        Assert.isTrue(s.files().get(0).file().endsWith("part-4.log"), s.files().get(0).file());
        Assert.isTrue(s.files().get(2).file().endsWith("part-2.log"), s.files().get(2).file());
        Assert.eq(3, s.lineCount());
        Assert.eq("Parts", s.label());
    }

    @Test
    public void warnsOncePerStateChange() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        Log.setConsoleStream(capture);
        Log.Level before = Log.level();
        Log.setLevel(Log.Level.INFO);
        try (Scanner scanner = new Scanner(List.of(source("app", "gone.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            await(scanner, "app", s -> s.status() == Status.MISSING, "missing");
            Thread.sleep(900);   // several more scans
            Temp.file(dir, "gone.log", "back\n");
            await(scanner, "app", s -> s.status() == Status.OK, "ok");
            Thread.sleep(500);
        } finally {
            Log.setConsoleStream(null);
            Log.setLevel(before);
        }
        String text = bytes.toString(StandardCharsets.UTF_8);
        Assert.eq(1, count(text, "source 'app': no file matches"), text);
        Assert.eq(1, count(text, "source 'app': ok again"), text);
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    public void closeIsIdempotentAndStopsThreads() throws Exception {
        Temp.file(dir, "app.log", "x\n");
        Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofMillis(200), 10)));
        scanner.start();
        await(scanner, "app", s -> s.status() == Status.OK, "scan");
        Assert.isTrue(scanThreadsAlive(), "scan thread running");
        long t0 = System.nanoTime();
        scanner.close();
        scanner.close();
        Assert.isTrue((System.nanoTime() - t0) / 1_000_000 < 2000, "close is quick");
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (scanThreadsAlive() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        Assert.isFalse(scanThreadsAlive(), "scan threads stopped");
        scanner.start();   // no effect after close
        Assert.isFalse(scanThreadsAlive(), "start after close does nothing");
    }

    @Test
    public void scanThreadsAreDaemonsWithClearNames() throws Exception {
        Temp.file(dir, "app.log", "x\n");
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", dir, Duration.ofMillis(200), 10)))) {
            scanner.start();
            await(scanner, "app", s -> s.status() == Status.OK, "scan");
            List<Thread> threads = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.getName().startsWith("applogger-scan-")).toList();
            Assert.isFalse(threads.isEmpty(), "threads exist");
            for (Thread t : threads) {
                Assert.isTrue(t.isDaemon(), t.getName() + " is a daemon");
                Assert.isTrue(t.getName().matches("applogger-scan-(worker-)?\\d+"), t.getName());
            }
        }
    }
}
