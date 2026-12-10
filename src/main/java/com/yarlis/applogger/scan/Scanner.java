/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.scan;

import com.yarlis.applogger.config.Match;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.tail.PathResolver;
import com.yarlis.applogger.tail.RegexTimeoutException;
import com.yarlis.applogger.tail.TailOptions;
import com.yarlis.applogger.tail.TailReader;
import com.yarlis.applogger.tail.TailResult;
import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.io.IOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Scans every source on its own fixed-delay schedule and publishes immutable
 * {@link SourceSnapshot}s (SPEC §5).
 *
 * <p>A scan never hangs the scanner: its body runs on a fresh daemon worker thread
 * and the scheduler waits at most {@link #SCAN_TIMEOUT}. A worker that is stuck
 * (for example inside {@code open()} of a FIFO swapped in for the log file) is
 * interrupted and left behind; while it is still stuck no second worker is started
 * for that source, so each source holds at most one stuck thread. A failed scan,
 * whatever it threw, always publishes an {@code error} snapshot instead of leaving
 * stale lines marked {@code ok}.
 */
public final class Scanner implements AutoCloseable {

    /** Minimum gap between two forced refreshes of the same source. */
    static final long REFRESH_GAP_NANOS = TimeUnit.SECONDS.toNanos(1);
    /** Longest a refresh waits for a scan of the same source that is already running. */
    static final long REFRESH_WAIT_NANOS = TimeUnit.SECONDS.toNanos(3);
    /** How many refresh callers may wait for one source at the same time. */
    static final int MAX_REFRESH_WAITERS = 4;
    /** Longest a single scan may take before the source is reported as {@code error}. */
    static final Duration SCAN_TIMEOUT = Duration.ofSeconds(30);
    /** Time include/exclude matching may take per file per scan. */
    static final Duration MATCH_BUDGET = TailReader.DEFAULT_MATCH_BUDGET;
    private static final int MAX_THREADS = 4;

    /** Reads the tail of one file; the real one is {@link TailReader#read(Path, TailOptions, boolean, Duration)}. */
    interface FileReader {
        TailResult read(Path file, TailOptions options, boolean followSymlinks, Duration matchBudget)
                throws IOException;
    }

    private final Map<String, State> states = new LinkedHashMap<>();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger workerCounter = new AtomicInteger();
    private final FileReader reader;
    private final Duration scanTimeout;
    private final Duration matchBudget;
    private final ThreadFactory workers;
    private volatile ScheduledExecutorService executor;

    /** Per-source mutable state. */
    private static final class State {
        final SourceConfig config;
        final AtomicReference<SourceSnapshot> current = new AtomicReference<>();
        final ReentrantLock lock = new ReentrantLock();
        final AtomicInteger refreshWaiters = new AtomicInteger();
        volatile Instant nextScanAt;
        /** The worker thread of the latest scan; may still be alive (stuck) after a timeout. */
        volatile Thread worker;
        /**
         * Opened by the latest scan's worker when it has finished. This, not
         * {@link Thread#isAlive()}, says whether that scan is still blocked: a thread stays
         * alive for a moment after its work is done, and a scan that starts in that moment
         * (a refresh right behind a scheduled scan, or the reverse) must not be refused.
         */
        volatile CountDownLatch workerDone;
        /** The file the current worker is busy with, for timeout messages. */
        volatile Path reading;
        long lastForcedNanos;
        boolean forcedBefore;
        String lastReported = Status.PENDING.id();

        State(SourceConfig config) {
            this.config = config;
            current.set(pending(config, null));
        }
    }

    public Scanner(List<SourceConfig> sources) {
        this(sources, TailReader::read, SCAN_TIMEOUT, MATCH_BUDGET);
    }

    /** Test seam: inject the file reader, the scan timeout and the regex budget. */
    Scanner(List<SourceConfig> sources, FileReader reader, Duration scanTimeout, Duration matchBudget) {
        this(sources, reader, scanTimeout, matchBudget, null);
    }

    /** Test seam: also inject how scan worker threads are created ({@code null} for the default). */
    Scanner(List<SourceConfig> sources, FileReader reader, Duration scanTimeout, Duration matchBudget,
            ThreadFactory workers) {
        this.reader = reader;
        this.scanTimeout = scanTimeout;
        this.matchBudget = matchBudget;
        this.workers = workers != null ? workers : this::newWorker;
        for (SourceConfig source : sources) {
            if (states.putIfAbsent(source.name(), new State(source)) != null) {
                throw new IllegalArgumentException("duplicate source name: " + source.name());
            }
        }
    }

    /** Starts the schedule; every source is scanned immediately, then after each interval. */
    public void start() {
        if (closed.get() || !started.compareAndSet(false, true)) {
            return;
        }
        AtomicInteger counter = new AtomicInteger();
        int threads = Math.max(1, Math.min(MAX_THREADS, states.size()));
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "applogger-scan-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        executor = pool;
        Instant now = Instant.now();
        for (State state : states.values()) {
            state.nextScanAt = now;
            state.current.set(pending(state.config, now));
            long interval = Math.max(1, state.config.interval().toMillis());
            pool.scheduleWithFixedDelay(() -> scheduledScan(state), 0, interval, TimeUnit.MILLISECONDS);
        }
    }

    /** Latest snapshot of {@code name}. */
    public Optional<SourceSnapshot> snapshot(String name) {
        State state = states.get(name);
        return state == null ? Optional.empty() : Optional.of(state.current.get());
    }

    /** Latest snapshots of every source, in configuration order. */
    public List<SourceSnapshot> snapshots() {
        List<SourceSnapshot> list = new ArrayList<>(states.size());
        for (State state : states.values()) {
            list.add(state.current.get());
        }
        return list;
    }

    /** The configured sources, in order. */
    public List<SourceConfig> sources() {
        List<SourceConfig> list = new ArrayList<>(states.size());
        for (State state : states.values()) {
            list.add(state.config);
        }
        return list;
    }

    /**
     * Scans {@code name} now and returns the new snapshot. When a scan of that source
     * is already running, waits up to three seconds for its result instead of starting
     * another one (at most four callers wait per source; the rest get the existing
     * snapshot at once). Also returns the existing snapshot when the previous forced
     * scan ended less than a second ago.
     *
     * @throws NoSuchElementException for an unknown source
     */
    public SourceSnapshot refresh(String name) {
        State state = states.get(name);
        if (state == null) {
            throw new NoSuchElementException("unknown source: " + name);
        }
        SourceSnapshot before = state.current.get();
        boolean locked = state.lock.tryLock();
        if (!locked) {
            // A scan is already running, and its result is exactly what the caller wants: wait
            // for it briefly. Only a few callers may wait per source, and only for a bounded
            // time, so a blocked source can never park the HTTP workers behind it.
            int waiting = state.refreshWaiters.incrementAndGet();
            try {
                if (waiting <= MAX_REFRESH_WAITERS) {
                    locked = state.lock.tryLock(REFRESH_WAIT_NANOS, TimeUnit.NANOSECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                state.refreshWaiters.decrementAndGet();
            }
            if (!locked) {
                return state.current.get();
            }
        }
        try {
            SourceSnapshot current = state.current.get();
            if (current != before) {
                return current;   // a scan finished while we waited: that is the fresh result
            }
            if (state.forcedBefore && System.nanoTime() - state.lastForcedNanos < REFRESH_GAP_NANOS) {
                return current;
            }
            SourceSnapshot snapshot = runScan(state, state.nextScanAt);
            publish(state, snapshot);
            state.forcedBefore = true;
            state.lastForcedNanos = System.nanoTime();   // the gap counts from the END of the forced scan
            return snapshot;
        } finally {
            state.lock.unlock();
        }
    }

    /**
     * Runs one scan of {@code state} on a fresh worker thread and waits at most the scan
     * timeout. Never throws and never blocks longer than the timeout.
     */
    private SourceSnapshot runScan(State state, Instant next) {
        SourceConfig config = state.config;
        CountDownLatch previous = state.workerDone;
        if (previous != null && previous.getCount() != 0) {
            return failed(config, next, "previous scan is still blocked (reading " + reading(state) + ")");
        }
        AtomicReference<SourceSnapshot> result = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker;
        try {
            worker = workers.newThread(() -> {
                try {
                    result.set(scan(config, next, reader, matchBudget, path -> state.reading = path));
                } catch (Throwable t) {
                    result.set(failed(config, next, describe(t, null)));
                } finally {
                    done.countDown();
                }
            });
            state.reading = null;
            state.worker = worker;
            state.workerDone = done;
            worker.start();
        } catch (Throwable t) {
            // The worker never ran (for example "unable to create native thread"), so nothing
            // is blocked: open the latch, or every later scan of this source would be refused.
            done.countDown();
            String reason = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            return failed(config, next, "could not start the scan worker: " + reason);
        }
        try {
            if (done.await(scanTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
                return result.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            worker.interrupt();
            return failed(config, next, "scan interrupted");
        }
        worker.interrupt();
        return failed(config, next, "scan timed out after " + format(scanTimeout) + " (blocked reading "
                + reading(state) + ")");
    }

    private Thread newWorker(Runnable body) {
        Thread worker = new Thread(body, "applogger-scan-worker-" + workerCounter.incrementAndGet());
        worker.setDaemon(true);
        return worker;
    }

    private static String reading(State state) {
        Path path = state.reading;
        return path != null ? path.toString() : state.config.path();
    }

    private static String format(Duration d) {
        long ms = d.toMillis();
        return ms % 1000 == 0 ? ms / 1000 + " s" : ms + " ms";
    }

    private static SourceSnapshot failed(SourceConfig source, Instant next, String error) {
        return new SourceSnapshot(source.name(), source.label(), source.path(), Status.ERROR, error, Instant.now(),
                next, 0, source.interval().toMillis(), source.lines(), List.of());
    }

    private void scheduledScan(State state) {
        if (closed.get()) {
            return;
        }
        state.lock.lock();
        try {
            Instant started = Instant.now();
            SourceSnapshot snapshot = runScan(state, null);
            Instant next = Instant.now().plusMillis(state.config.interval().toMillis());
            state.nextScanAt = next;
            if (!closed.get()) {
                publish(state, snapshot.withNextScanAt(next));
            }
            if (Log.isDebug()) {
                Log.debug("scanned '" + state.config.name() + "' at " + started + ": " + snapshot.status().id()
                        + ", " + snapshot.lineCount() + " lines in " + snapshot.scanDurationMs() + " ms");
            }
        } catch (Throwable t) {
            // never let an exception cancel the schedule
            if (!closed.get()) {
                Log.error("scan of source '" + state.config.name() + "' failed unexpectedly", t);
            }
        } finally {
            state.lock.unlock();
        }
    }

    private void publish(State state, SourceSnapshot snapshot) {
        state.current.set(snapshot);
        String key = snapshot.status().id() + (snapshot.error() == null ? "" : ":" + snapshot.error());
        if (key.equals(state.lastReported) || closed.get()) {
            return;
        }
        String previous = state.lastReported;
        state.lastReported = key;
        String name = state.config.name();
        switch (snapshot.status()) {
            case MISSING:
                Log.warn("source '" + name + "': no file matches " + state.config.path());
                break;
            case ERROR:
                Log.warn("source '" + name + "': " + snapshot.error());
                break;
            case OK:
                if (previous.startsWith(Status.PENDING.id())) {
                    Log.debug("source '" + name + "': ok");
                } else {
                    Log.info("source '" + name + "': ok again");
                }
                break;
            default:
                break;
        }
    }

    /**
     * Scans one source synchronously without any scheduler state (used by
     * {@code applogger tail} and by the scheduler itself). Never throws.
     *
     * @param nextScanAt value for {@link SourceSnapshot#nextScanAt()}
     */
    public static SourceSnapshot scan(SourceConfig source, Instant nextScanAt) {
        return scan(source, nextScanAt, TailReader::read, MATCH_BUDGET, path -> { });
    }

    static SourceSnapshot scan(SourceConfig source, Instant nextScanAt, FileReader reader, Duration budget,
                               Consumer<Path> progress) {
        Instant scannedAt = Instant.now();
        long t0 = System.nanoTime();
        List<FileSnapshot> files = new ArrayList<>();
        Status status;
        String error = null;
        try {
            List<Path> paths = PathResolver.resolve(source.path(), source.baseDir(),
                    source.match() == Match.ALL, source.maxFiles(), Platform.isWindows(), source.followSymlinks());
            TailOptions options = new TailOptions(source.lines(), source.charset(), source.maxLineLength(),
                    source.maxScanBytes(), source.include(), source.exclude());
            int failures = 0;
            int vanished = 0;
            for (Path path : paths) {
                progress.accept(path);
                FileSnapshot file = readFile(path, options, source.followSymlinks(), reader, budget);
                if (file == null) {
                    vanished++;
                    continue;
                }
                if (file.error() != null) {
                    failures++;
                    if (error == null) {
                        error = file.error();
                    }
                }
                files.add(file);
            }
            if (paths.isEmpty() || vanished == paths.size()) {
                status = Status.MISSING;
                error = null;
                files.clear();
            } else if (failures == files.size()) {
                status = Status.ERROR;
            } else {
                status = Status.OK;
                error = null;
            }
        } catch (Throwable t) {
            status = Status.ERROR;
            error = describe(t, null);
            files.clear();
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        return new SourceSnapshot(source.name(), source.label(), source.path(), status, error, scannedAt,
                nextScanAt, ms, source.interval().toMillis(), source.lines(), files);
    }

    /** Reads one file; {@code null} when it vanished between resolution and reading. Never throws. */
    private static FileSnapshot readFile(Path path, TailOptions options, boolean follow, FileReader reader,
                                         Duration budget) {
        String name = path.toString();
        long size = -1;
        Instant modified = null;
        try {
            BasicFileAttributes attrs = follow
                    ? Files.readAttributes(path, BasicFileAttributes.class)
                    : Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            size = attrs.size();
            modified = attrs.lastModifiedTime().toInstant();
            TailResult result = reader.read(path, options, follow, budget);
            return new FileSnapshot(name, result.size(), modified, result.truncated(), null, result.lines());
        } catch (NoSuchFileException e) {
            return null;
        } catch (ClosedByInterruptException e) {
            Thread.currentThread().interrupt();
            return new FileSnapshot(name, size, modified, false, "scan interrupted", List.of());
        } catch (Throwable t) {
            // Whatever happened, report it on the source instead of keeping a stale snapshot.
            return new FileSnapshot(name, size, modified, false, describe(t, path), List.of());
        }
    }

    private static String describe(Throwable e, Path path) {
        if (e instanceof RegexTimeoutException || e instanceof StackOverflowError) {
            return RegexTimeoutException.MESSAGE;
        }
        if (e instanceof OutOfMemoryError) {
            return "out of memory while reading; lower 'lines' or 'max-scan-bytes', or raise the JVM heap";
        }
        if (e instanceof AccessDeniedException) {
            return "permission denied: " + (path != null ? path : e.getMessage());
        }
        if (e instanceof NoSuchFileException) {
            return "file not found: " + (path != null ? path : e.getMessage());
        }
        if (e.getClass() == IOException.class && e.getMessage() != null) {
            return e.getMessage();   // our own messages, e.g. "not a regular file: /path"
        }
        return Log.describe(e);
    }

    private static SourceSnapshot pending(SourceConfig source, Instant next) {
        return new SourceSnapshot(source.name(), source.label(), source.path(), Status.PENDING, null, null, next, 0,
                source.interval().toMillis(), source.lines(), List.of());
    }

    /**
     * Stops the schedule and waits briefly for running scans; stuck workers are
     * interrupted and abandoned (they are daemon threads). Idempotent, returns within about 2 s.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (State state : states.values()) {
            Thread worker = state.worker;
            if (worker != null) {
                worker.interrupt();
            }
        }
        ScheduledExecutorService pool = executor;
        if (pool != null) {
            pool.shutdownNow();
            try {
                if (!pool.awaitTermination(1500, TimeUnit.MILLISECONDS)) {
                    Log.debug("scanner threads still busy after close");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
