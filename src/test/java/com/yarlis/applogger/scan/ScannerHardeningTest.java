/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.scan;

import com.yarlis.applogger.config.Defaults;
import com.yarlis.applogger.config.Match;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.tail.RegexTimeoutException;
import com.yarlis.applogger.tail.TailOptions;
import com.yarlis.applogger.tail.TailReader;
import com.yarlis.applogger.tail.TailResult;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Scans must never hang the scanner, the HTTP workers, or silently keep stale lines. */
public class ScannerHardeningTest {

    private static final Pattern CATASTROPHIC = Pattern.compile("ERROR.*Exception.*at .*timeout");

    private final Path dir = Temp.dir();

    private SourceConfig source(String name, String file, Duration interval, Pattern include) {
        Defaults d = new Defaults(10, interval, StandardCharsets.UTF_8, 8192, 16L << 20, Match.NEWEST, 10);
        return new SourceConfig(name, name, file, dir, 10, interval, d.charset(), 8192, 16L << 20, Match.NEWEST,
                10, include, null);
    }

    /**
     * A worker thread stays alive for a moment after its scan is done. A scan that starts in
     * that moment (the scheduled scan right behind a refresh, or the reverse) used to be
     * refused with "previous scan is still blocked", and with a long interval the source then
     * showed that error until the next scheduled scan. Here every worker lingers on purpose.
     */
    @Test
    public void finishedWorkerThatIsStillAliveIsNotABlockedScan() throws Exception {
        Temp.file(dir, "app.log", "one\n");
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.ThreadFactory lingering = body -> {
            Thread worker = new Thread(() -> {
                body.run();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "lingering-scan-worker");
            worker.setDaemon(true);
            return worker;
        };
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", Duration.ofHours(1), null)),
                TailReader::read, Duration.ofSeconds(5), Duration.ofSeconds(2), lingering)) {
            SourceSnapshot forced = scanner.refresh("app");
            Assert.eq(Status.OK, forced.status(), String.valueOf(forced.error()));
            scanner.start();   // the scheduled scan runs while the refresh's worker thread is still alive
            Assert.isTrue(await(() -> scanner.snapshot("app").orElseThrow().status() != Status.PENDING, 5000),
                    "scheduled scan ran");
            SourceSnapshot scheduled = scanner.snapshot("app").orElseThrow();
            Assert.eq(Status.OK, scheduled.status(), String.valueOf(scheduled.error()));
            Assert.eq(List.of("one"), scheduled.files().get(0).lines());
        } finally {
            release.countDown();
        }
    }

    /**
     * A worker thread that cannot be started ("unable to create native thread") fails that
     * one scan with a clear error. It must not leave the source refusing every later scan
     * as "still blocked", and must not throw at the caller.
     */
    @Test
    public void workerThatCannotStartDoesNotWedgeTheSource() throws Exception {
        Temp.file(dir, "app.log", "one\n");
        AtomicBoolean failNext = new AtomicBoolean(true);
        java.util.concurrent.ThreadFactory flaky = body -> {
            if (failNext.getAndSet(false)) {
                return new Thread(body, "never-starts") {
                    @Override
                    public void start() {
                        throw new OutOfMemoryError("unable to create native thread");
                    }
                };
            }
            Thread worker = new Thread(body, "scan-worker");
            worker.setDaemon(true);
            return worker;
        };
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", Duration.ofHours(1), null)),
                TailReader::read, Duration.ofSeconds(5), Duration.ofSeconds(2), flaky)) {
            SourceSnapshot first = scanner.refresh("app");
            Assert.eq(Status.ERROR, first.status());
            Assert.eq("could not start the scan worker: unable to create native thread", first.error());
            scanner.start();
            Assert.isTrue(await(() -> scanner.snapshot("app").orElseThrow().status() != Status.PENDING, 5000),
                    "scheduled scan ran");
            SourceSnapshot next = scanner.snapshot("app").orElseThrow();
            Assert.eq(Status.OK, next.status(), String.valueOf(next.error()));
        }
    }

    /** A reader that blocks, ignoring interrupts, like open() on a FIFO without a writer. */
    private static final class BlockingReader implements Scanner.FileReader {
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger entered = new AtomicInteger();
        final String blockOn;

        BlockingReader(String blockOn) {
            this.blockOn = blockOn;
        }

        @Override
        public TailResult read(Path file, TailOptions options, boolean follow, Duration budget)
                throws java.io.IOException {
            if (file.getFileName().toString().contains(blockOn)) {
                entered.incrementAndGet();
                while (true) {
                    try {
                        if (release.await(10, TimeUnit.SECONDS)) {
                            break;
                        }
                    } catch (InterruptedException ignored) {
                        // stuck in the kernel: interrupts do nothing
                    }
                }
            }
            return TailReader.read(file, options, follow, budget);
        }
    }

    private static boolean await(java.util.function.BooleanSupplier condition, long millis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.sleep(20);
        }
        return true;
    }

    /**
     * While a scan is stuck, refresh callers must not pile up behind it: a few may wait
     * (briefly) for its result, everyone else is answered at once, and no second scan starts.
     */
    @Test
    public void refreshNeverPilesUpBehindARunningScan() throws Exception {
        Temp.file(dir, "stuck.log", "x\n");
        BlockingReader reader = new BlockingReader("stuck");
        Scanner scanner = new Scanner(List.of(source("app", "stuck.log", Duration.ofHours(1), null)), reader,
                Duration.ofSeconds(20), Duration.ofSeconds(2));
        Thread first = new Thread(() -> scanner.refresh("app"), "test-refresh");
        first.setDaemon(true);
        first.start();
        try {
            Assert.isTrue(await(() -> reader.entered.get() == 1, 5000), "first refresh is reading");
            int callers = 32;
            List<SourceSnapshot> answers = java.util.Collections.synchronizedList(new ArrayList<>());
            AtomicInteger immediate = new AtomicInteger();
            List<Thread> threads = new ArrayList<>();
            long t0 = System.nanoTime();
            for (int i = 0; i < callers; i++) {
                Thread t = new Thread(() -> {
                    long start = System.nanoTime();
                    answers.add(scanner.refresh("app"));
                    if (System.nanoTime() - start < 500_000_000L) {
                        immediate.incrementAndGet();
                    }
                }, "test-refresh-" + i);
                t.setDaemon(true);
                threads.add(t);
                t.start();
            }
            for (Thread t : threads) {
                t.join(Scanner.REFRESH_WAIT_NANOS / 1_000_000 + 5000);
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Assert.eq(callers, answers.size(), "every caller was answered");
            Assert.isTrue(ms < Scanner.REFRESH_WAIT_NANOS / 1_000_000 + 2000,
                    "all refreshes answered within the bounded wait, took " + ms + " ms");
            Assert.isTrue(immediate.get() >= callers - Scanner.MAX_REFRESH_WAITERS,
                    "all but " + Scanner.MAX_REFRESH_WAITERS + " callers answered at once: " + immediate.get());
            for (SourceSnapshot s : answers) {
                Assert.eq(Status.PENDING, s.status());
            }
            Assert.eq(1, reader.entered.get(), "no second scan was started");
        } finally {
            reader.release.countDown();
            first.join(5000);
            scanner.close();
        }
    }

    /** A refresh that arrives while a scan is running gets that scan's fresh result. */
    @Test
    public void refreshDuringAScanReturnsItsResult() throws Exception {
        Temp.file(dir, "slow.log", "fresh line\n");
        AtomicInteger reads = new AtomicInteger();
        Scanner.FileReader slow = (file, options, follow, budget) -> {
            reads.incrementAndGet();
            try {
                Thread.sleep(600);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return TailReader.read(file, options, follow, budget);
        };
        try (Scanner scanner = new Scanner(List.of(source("app", "slow.log", Duration.ofHours(1), null)), slow,
                Duration.ofSeconds(20), Duration.ofSeconds(2))) {
            Thread first = new Thread(() -> scanner.refresh("app"), "test-refresh");
            first.setDaemon(true);
            first.start();
            Assert.isTrue(await(() -> reads.get() == 1, 5000), "first scan is running");
            SourceSnapshot answer = scanner.refresh("app");
            Assert.eq(Status.OK, answer.status(), "the waiting caller gets the finished scan, not 'pending'");
            Assert.eq(List.of("fresh line"), answer.files().get(0).lines());
            Assert.eq(1, reads.get(), "and no second scan was needed");
            first.join(5000);
        }
    }

    @Test
    public void refreshRateLimitCountsFromTheEndOfTheScan() throws Exception {
        Temp.file(dir, "slow.log", "x\n");
        AtomicInteger reads = new AtomicInteger();
        Scanner.FileReader slow = (file, options, follow, budget) -> {
            reads.incrementAndGet();
            try {
                Thread.sleep(1200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return TailReader.read(file, options, follow, budget);
        };
        try (Scanner scanner = new Scanner(List.of(source("app", "slow.log", Duration.ofHours(1), null)), slow,
                Duration.ofSeconds(20), Duration.ofSeconds(2))) {
            SourceSnapshot first = scanner.refresh("app");
            SourceSnapshot second = scanner.refresh("app");
            Assert.isTrue(first == second, "a scan that took 1.2 s does not open the gap by itself");
            Assert.eq(1, reads.get());
        }
    }

    @Test
    public void catastrophicRegexBecomesAnErrorWithinTheBudget() throws Exception {
        StringBuilder line = new StringBuilder("ERROR ");
        while (line.length() < 8000) {
            line.append("Exception at worker ");
        }
        Temp.file(dir, "app.log", "ok line\n" + line + "\n");
        // straight through the reader
        long t0 = System.nanoTime();
        TailOptions o = new TailOptions(10, StandardCharsets.UTF_8, 8192, 1 << 20, CATASTROPHIC, null);
        Assert.throwsType(RegexTimeoutException.class,
                () -> TailReader.read(dir.resolve("app.log"), o, false, Duration.ofMillis(200)));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Assert.isTrue(ms < 3000, "stopped soon after the 200 ms budget, took " + ms + " ms");

        // through the scanner: the source becomes an error with a helpful message
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", Duration.ofHours(1), CATASTROPHIC)),
                TailReader::read, Duration.ofSeconds(20), Duration.ofMillis(200))) {
            SourceSnapshot s = scanner.refresh("app");
            Assert.eq(Status.ERROR, s.status());
            Assert.eq("include/exclude took too long on a line; simplify the pattern (avoid several .* and"
                    + " nested repetition)", s.error());
        }
        // the default budget is 2 s
        Assert.eq(Duration.ofSeconds(2), Scanner.MATCH_BUDGET);
    }

    @Test
    public void budgetIsPerFileNotPerLine() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            sb.append("INFO line ").append(i).append('\n');
        }
        Temp.file(dir, "many.log", sb.toString());
        TailOptions o = new TailOptions(5, StandardCharsets.UTF_8, 8192, 1 << 20, Pattern.compile("line 1\\d{3}$"),
                null);
        TailResult r = TailReader.read(dir.resolve("many.log"), o, false, Duration.ofSeconds(2));
        Assert.eq(List.of("INFO line 1995", "INFO line 1996", "INFO line 1997", "INFO line 1998", "INFO line 1999"),
                r.lines(), "cheap patterns are unaffected");
    }

    @Test
    public void anErrorThrownByTheReaderNeverLeavesStaleOkLines() throws Exception {
        Temp.file(dir, "app.log", "good\n");
        AtomicBoolean explode = new AtomicBoolean();
        Scanner.FileReader reader = (file, options, follow, budget) -> {
            if (explode.get()) {
                throw new LinkageError("simulated VM-level failure");
            }
            return TailReader.read(file, options, follow, budget);
        };
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", Duration.ofHours(1), null)), reader,
                Duration.ofSeconds(20), Duration.ofSeconds(2))) {
            Assert.eq(Status.OK, scanner.refresh("app").status());
            explode.set(true);
            Thread.sleep(1100);
            SourceSnapshot s = scanner.refresh("app");
            Assert.eq(Status.ERROR, s.status());
            Assert.contains(s.error(), "simulated VM-level failure");
            Assert.eq(0, s.lineCount());
            Assert.eq(Status.ERROR, scanner.snapshot("app").orElseThrow().status());
        }
    }

    @Test
    public void stackOverflowInTheRegexEngineIsReported() throws Exception {
        Temp.file(dir, "app.log", "x\n");
        Scanner.FileReader reader = (file, options, follow, budget) -> {
            throw new StackOverflowError();
        };
        try (Scanner scanner = new Scanner(List.of(source("app", "app.log", Duration.ofHours(1), null)), reader,
                Duration.ofSeconds(20), Duration.ofSeconds(2))) {
            SourceSnapshot s = scanner.refresh("app");
            Assert.eq(Status.ERROR, s.status());
            Assert.eq(RegexTimeoutException.MESSAGE, s.error());
        }
    }

    @Test(timeoutSeconds = 60)
    public void watchdogReportsAStuckScanAndKeepsOtherSourcesGoing() throws Exception {
        Temp.file(dir, "stuck.log", "x\n");
        Path fine = Temp.file(dir, "fine.log", "one\n");
        BlockingReader reader = new BlockingReader("stuck");
        Scanner scanner = new Scanner(List.of(
                source("stuck", "stuck.log", Duration.ofMillis(200), null),
                source("fine", "fine.log", Duration.ofMillis(200), null)), reader,
                Duration.ofMillis(300), Duration.ofSeconds(2));
        try {
            scanner.start();
            Assert.isTrue(await(() -> scanner.snapshot("stuck").orElseThrow().status() == Status.ERROR, 5000),
                    "stuck source reported");
            SourceSnapshot stuck = scanner.snapshot("stuck").orElseThrow();
            Assert.eq("scan timed out after 300 ms (blocked reading " + dir.resolve("stuck.log") + ")",
                    stuck.error());

            Assert.isTrue(await(() -> scanner.snapshot("fine").orElseThrow().lineCount() == 1, 5000), "fine ok");
            Temp.append(fine, "two\n");
            Assert.isTrue(await(() -> scanner.snapshot("fine").orElseThrow().lineCount() == 2, 5000),
                    "other sources keep updating while one is stuck");

            Assert.isTrue(await(() -> String.valueOf(scanner.snapshot("stuck").orElseThrow().error())
                    .startsWith("previous scan is still blocked"), 5000), "later scans say the worker is stuck");
            Thread.sleep(600);
            Assert.eq(1, reader.entered.get(), "no second worker for a source whose worker is stuck");
            long workers = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.isAlive() && t.getName().startsWith("applogger-scan-worker-")
                            && t.getState() != Thread.State.TERMINATED)
                    .filter(t -> java.util.Arrays.stream(t.getStackTrace())
                            .anyMatch(f -> f.getClassName().contains("BlockingReader")))
                    .count();
            Assert.eq(1L, workers, "exactly one stuck worker thread");
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (t.getName().startsWith("applogger-scan-")) {
                    Assert.isTrue(t.isDaemon(), t.getName() + " is a daemon");
                }
            }

            long t0 = System.nanoTime();
            scanner.close();
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Assert.isTrue(ms < 2500, "close returned in " + ms + " ms despite a stuck worker");
        } finally {
            reader.release.countDown();
            scanner.close();
        }
    }

    @Test
    public void scanTimeoutDefaultsToThirtySeconds() {
        Assert.eq(Duration.ofSeconds(30), Scanner.SCAN_TIMEOUT);
    }
}
