/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads the last N lines of a file without reading the whole file (SPEC §4).
 *
 * <p>Fast path (ASCII-compatible charsets such as UTF-8, ISO-8859-x, windows-125x,
 * Shift_JIS, GBK): read backwards from the end in chunks, split on the {@code \n}
 * byte, and decode each complete line on its own, so multi-byte characters can never
 * be split. Only line boundaries are tracked while scanning; the bytes of a line are
 * taken from the current chunk or, for a line that spans chunks, read again with a
 * positional read limited to what {@code max-line-length} can use, so memory stays
 * bounded even for a gigantic single line.
 *
 * <p>Slow path (UTF-16, UTF-32 and other charsets where {@code \n} is not the single
 * byte 0x0A): read an aligned tail region, decode it, then split.
 */
public final class TailReader {

    /** Default chunk size: 64 KiB. */
    static final int DEFAULT_CHUNK = 64 * 1024;
    /** Upper bound on bytes the slow path loads into memory at once. */
    static final long SLOW_PATH_LIMIT = 64L * 1024 * 1024;
    /** First decode window of the slow path; it grows x4 while more lines are needed. */
    static final long SLOW_PATH_FIRST_WINDOW = 256L * 1024;
    /** Default regex budget: total time {@code include}/{@code exclude} may spend on one file per read. */
    public static final Duration DEFAULT_MATCH_BUDGET = Duration.ofSeconds(2);
    /** Character appended to a line that was cut. */
    public static final char ELLIPSIS = '…';

    private static final int MAX_ATTEMPTS = 3;
    private static final Map<Charset, Boolean> ASCII_COMPATIBLE = new ConcurrentHashMap<>();

    /** Test seam: runs after the size has been captured for an attempt, before any data is read. */
    interface Hook {
        void afterSize(long size, int attempt) throws IOException;
    }

    private final int chunkSize;
    private final Hook hook;

    public TailReader() {
        this(DEFAULT_CHUNK, null);
    }

    /** Package-private so tests can use tiny chunks to exercise boundary handling. */
    TailReader(int chunkSize) {
        this(chunkSize, null);
    }

    TailReader(int chunkSize, Hook hook) {
        if (chunkSize < 1) {
            throw new IllegalArgumentException("chunk size must be positive");
        }
        this.chunkSize = chunkSize;
        this.hook = hook;
    }

    /** Reads the last lines of {@code file}; refuses a symbolic link; default regex budget. */
    public static TailResult read(Path file, TailOptions options) throws IOException {
        return new TailReader().tail(file, options);
    }

    /**
     * Reads the last lines of {@code file}.
     *
     * @param followSymlinks when {@code false} the file is opened with {@code NOFOLLOW_LINKS}, so a
     *                       symbolic link (even one swapped in after the path was resolved) is refused
     * @param matchBudget    total time include/exclude matching may take for this file
     * @throws RegexTimeoutException when the regex budget is used up
     */
    public static TailResult read(Path file, TailOptions options, boolean followSymlinks, Duration matchBudget)
            throws IOException {
        return new TailReader().tail(file, options, followSymlinks, matchBudget);
    }

    /** Reads the last lines of {@code file}, refusing symbolic links. Results are ordered oldest → newest. */
    public TailResult tail(Path file, TailOptions options) throws IOException {
        return tail(file, options, false, DEFAULT_MATCH_BUDGET);
    }

    /** See {@link #read(Path, TailOptions, boolean, Duration)}. */
    public TailResult tail(Path file, TailOptions options, boolean followSymlinks, Duration matchBudget)
            throws IOException {
        Filter filter = new Filter(options, matchBudget);
        FileChannel opened;
        try {
            opened = followSymlinks
                    ? FileChannel.open(file, StandardOpenOption.READ)
                    : FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            // Linux reports O_NOFOLLOW on a link as a plain IOException ("Too many levels of symbolic links")
            if (!followSymlinks && Files.isSymbolicLink(file)) {
                throw new IOException(PathResolver.symlinkRefused(file));
            }
            throw e;
        }
        try (FileChannel channel = opened) {
            // Re-check what the path is now that it is open: a swap between resolution and open is refused.
            BasicFileAttributes attrs = followSymlinks
                    ? Files.readAttributes(file, BasicFileAttributes.class)
                    : Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) {
                throw new IOException(attrs.isSymbolicLink() ? PathResolver.symlinkRefused(file)
                        : "not a regular file: " + file);
            }
            for (int attempt = 1; ; attempt++) {
                long size = channel.size();
                if (hook != null) {
                    hook.afterSize(size, attempt);
                }
                try {
                    return isAsciiCompatible(options.charset())
                            ? new Fast(channel, size, options, filter).run()
                            : slow(channel, size, options, filter);
                } catch (ShrunkException e) {
                    if (attempt >= MAX_ATTEMPTS) {
                        throw new IOException("file kept shrinking while being read: " + file);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ fast path

    /** State of one fast-path read. */
    private final class Fast {
        private final FileChannel channel;
        private final long size;
        private final TailOptions options;
        private final Filter filter;
        private final CharsetDecoder decoder;
        private final boolean utf8;
        private final int capBytes;
        private final List<String> newestFirst = new ArrayList<>();
        private byte[] chunk;
        private long chunkStart;
        private int chunkLength;

        Fast(FileChannel channel, long size, TailOptions options, Filter filter) {
            this.channel = channel;
            this.size = size;
            this.options = options;
            this.filter = filter;
            this.decoder = decoder(options.charset());
            this.utf8 = options.charset().equals(StandardCharsets.UTF_8);
            // Enough bytes to produce more than maxLineLength characters for any charset
            // (at most 4 bytes per char), so decoding a prefix is always sufficient.
            long cap = (options.maxLineLength() + 2L) * 4 + 16;
            this.capBytes = (int) Math.min(Integer.MAX_VALUE - 16, cap);
        }

        TailResult run() throws IOException, ShrunkException {
            if (size == 0) {
                return new TailResult(List.of(), false, 0);
            }
            int wanted = options.lines();
            long limit = Math.max(0, size - options.maxScanBytes());
            long lineEnd = size;
            if (byteAt(size - 1) == '\n') {
                lineEnd = size - 1;   // a trailing terminator does not start a new line
            }
            chunk = new byte[(int) Math.min(chunkSize, size)];
            long pos = lineEnd;
            boolean done = false;
            while (pos > limit && !done) {
                int len = (int) Math.min(chunk.length, pos - limit);
                long start = pos - len;
                readFully(channel, ByteBuffer.wrap(chunk, 0, len), start);
                chunkStart = start;
                chunkLength = len;
                for (int i = len - 1; i >= 0; i--) {
                    if (chunk[i] == '\n') {
                        emit(start + i + 1, lineEnd);
                        lineEnd = start + i;
                        if (newestFirst.size() >= wanted) {
                            done = true;
                            break;
                        }
                    }
                }
                pos = start;
            }
            boolean truncated = false;
            if (!done) {
                if (pos <= 0) {
                    emit(0, lineEnd);  // the first line of the file
                } else {
                    // Scan limit hit. The oldest line is partial unless the byte before it is a terminator.
                    if (byteAt(pos - 1) == '\n') {
                        emit(pos, lineEnd);
                    }
                    truncated = newestFirst.size() < wanted;
                }
            }
            List<String> lines = new ArrayList<>(newestFirst.subList(0, Math.min(wanted, newestFirst.size())));
            Collections.reverse(lines);
            return new TailResult(lines, truncated, size);
        }

        /** Decodes, cuts, filters and records the line [start, end). */
        private void emit(long start, long end) throws IOException, ShrunkException {
            if (end > start && byteAt(end - 1) == '\r') {
                end--;
            }
            if (start == 0 && utf8 && end - start >= 3
                    && byteAt(0) == (byte) 0xEF && byteAt(1) == (byte) 0xBB && byteAt(2) == (byte) 0xBF) {
                start = 3;
                if (end == start && end >= size) {
                    return;   // the file holds nothing but a byte-order mark: no lines
                }
            }
            int len = (int) Math.min(end - start, capBytes);
            ByteBuffer bytes;
            if (start >= chunkStart && start + len <= chunkStart + chunkLength) {
                bytes = ByteBuffer.wrap(chunk, (int) (start - chunkStart), len);
            } else {
                bytes = ByteBuffer.allocate(len);
                readFully(channel, bytes, start);
                bytes.flip();
            }
            String text = cut(decode(decoder, bytes), options.maxLineLength());
            if (filter.accepts(text)) {
                newestFirst.add(text);
            }
        }

        private byte byteAt(long position) throws IOException, ShrunkException {
            if (chunk != null && position >= chunkStart && position < chunkStart + chunkLength) {
                return chunk[(int) (position - chunkStart)];
            }
            ByteBuffer one = ByteBuffer.allocate(1);
            readFully(channel, one, position);
            return one.get(0);
        }
    }

    // ------------------------------------------------------------------ slow path

    /**
     * UTF-16 / UTF-32: a newline byte can be half of another character, so the tail of
     * the file is decoded first and split afterwards. The decoded window starts small
     * and grows (x4) only while more lines are needed, so the usual "last 200 lines"
     * costs a few hundred kilobytes, not {@code max-scan-bytes}.
     */
    private static TailResult slow(FileChannel channel, long size, TailOptions options, Filter filter)
            throws IOException, ShrunkException {
        if (size == 0) {
            return new TailResult(List.of(), false, 0);
        }
        Charset charset = options.charset();
        int unit = unitSize(charset);
        charset = withByteOrder(channel, size, charset);
        long budget = Math.min(options.maxScanBytes(), SLOW_PATH_LIMIT);
        long window = Math.min(budget, SLOW_PATH_FIRST_WINDOW);
        while (true) {
            long start = Math.max(0, size - window);
            start = ((start + unit - 1) / unit) * unit;   // align up to a code-unit boundary
            int len = (int) (size - start);
            ByteBuffer bytes = ByteBuffer.allocate(len);
            readFully(channel, bytes, start);
            bytes.flip();
            String text = decode(decoder(charset), bytes);
            if (start == 0 && !text.isEmpty() && text.charAt(0) == '\uFEFF') {
                text = text.substring(1);
            }

            List<String> newestFirst = new ArrayList<>();
            if (!text.isEmpty()) {
                int lineEnd = text.length();
                if (text.charAt(lineEnd - 1) == '\n') {
                    lineEnd--;   // a trailing terminator does not start a new line
                }
                for (int i = lineEnd - 1; ; i--) {
                    if (i < 0 || text.charAt(i) == '\n') {
                        boolean partial = i < 0 && start > 0;   // cut off by the window, not a real line start
                        if (!partial) {
                            int from = i + 1;
                            int to = lineEnd;
                            if (to > from && text.charAt(to - 1) == '\r') {
                                to--;
                            }
                            // Copy at most what cut() can use, so one enormous line stays cheap.
                            int cap = (int) Math.min((long) to, (long) from + options.maxLineLength() + 2L);
                            String line = cut(text.substring(from, cap), options.maxLineLength());
                            if (filter.accepts(line)) {
                                newestFirst.add(line);
                            }
                        }
                        lineEnd = i;
                        if (i < 0 || newestFirst.size() >= options.lines()) {
                            break;
                        }
                    }
                }
            }
            boolean enough = newestFirst.size() >= options.lines();
            if (enough || start == 0 || window >= budget) {
                Collections.reverse(newestFirst);
                return new TailResult(newestFirst, start > 0 && !enough, size);
            }
            window = Math.min(budget, window * 4);
        }
    }

    /** Code-unit size in bytes for the slow path. */
    static int unitSize(Charset charset) {
        String name = charset.name().toUpperCase(Locale.ROOT);
        if (name.contains("UTF-32") || name.contains("UTF_32")) {
            return 4;
        }
        if (name.contains("UTF-16") || name.contains("UTF_16") || name.contains("UNICODE")) {
            return 2;
        }
        return 1;
    }

    /** For BOM-sensitive {@code UTF-16} / {@code UTF-32}, pick the byte order from the file's BOM (default big-endian). */
    private static Charset withByteOrder(FileChannel channel, long size, Charset charset)
            throws IOException, ShrunkException {
        String name = charset.name().toUpperCase(Locale.ROOT);
        if (name.equals("UTF-16") && size >= 2) {
            ByteBuffer bom = ByteBuffer.allocate(2);
            readFully(channel, bom, 0);
            boolean little = bom.get(0) == (byte) 0xFF && bom.get(1) == (byte) 0xFE;
            return little ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
        }
        if (name.equals("UTF-32") && size >= 4) {
            ByteBuffer bom = ByteBuffer.allocate(4);
            readFully(channel, bom, 0);
            boolean little = bom.get(0) == (byte) 0xFF && bom.get(1) == (byte) 0xFE
                    && bom.get(2) == 0 && bom.get(3) == 0;
            return Charset.forName(little ? "UTF-32LE" : "UTF-32BE");
        }
        return charset;
    }

    // ------------------------------------------------------------------ shared helpers

    /** True when {@code \n} and {@code \r} are the single bytes 0x0A / 0x0D and never part of another character. */
    static boolean isAsciiCompatible(Charset charset) {
        return ASCII_COMPATIBLE.computeIfAbsent(charset, cs -> {
            if (unitSize(cs) != 1 || !cs.canEncode()) {
                return false;
            }
            try {
                ByteBuffer encoded = cs.newEncoder().encode(CharBuffer.wrap("\n\rA"));
                return encoded.remaining() == 3 && encoded.get(0) == 0x0A && encoded.get(1) == 0x0D
                        && encoded.get(2) == 0x41;
            } catch (CharacterCodingException | RuntimeException e) {
                return false;
            }
        });
    }

    private static CharsetDecoder decoder(Charset charset) {
        return charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
    }

    private static String decode(CharsetDecoder decoder, ByteBuffer bytes) {
        try {
            return decoder.decode(bytes).toString();
        } catch (CharacterCodingException e) {
            // cannot happen with REPLACE; be defensive anyway
            return "";
        }
    }

    /** Cuts {@code text} to at most {@code max} characters, the last being {@link #ELLIPSIS}. */
    static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int keep = max - 1;
        if (keep > 0 && Character.isHighSurrogate(text.charAt(keep - 1))) {
            keep--;
        }
        return text.substring(0, keep) + ELLIPSIS;
    }

    /** Fills {@code buffer} from {@code position}; a premature end of file means the file shrank. */
    private static void readFully(FileChannel channel, ByteBuffer buffer, long position)
            throws IOException, ShrunkException {
        long pos = position;
        while (buffer.hasRemaining()) {
            int n = channel.read(buffer, pos);
            if (n < 0) {
                throw new ShrunkException();
            }
            pos += n;
        }
    }

    /**
     * Applies include/exclude with a time budget for the whole file. Regexes run on
     * untrusted text; catastrophic backtracking on one long line could otherwise burn
     * minutes of CPU per scan.
     */
    static final class Filter {
        private final TailOptions options;
        private long remainingNanos;

        Filter(TailOptions options, Duration budget) {
            this.options = options;
            this.remainingNanos = budget == null ? Long.MAX_VALUE / 4 : Math.max(0, budget.toNanos());
        }

        boolean accepts(String line) {
            if (options.include() == null && options.exclude() == null) {
                return true;
            }
            long start = System.nanoTime();
            CharSequence text = new DeadlineText(line, start + remainingNanos);
            try {
                return (options.include() == null || options.include().matcher(text).find())
                        && (options.exclude() == null || !options.exclude().matcher(text).find());
            } catch (StackOverflowError e) {
                throw new RegexTimeoutException();
            } finally {
                remainingNanos -= System.nanoTime() - start;
            }
        }
    }

    /** A line whose {@code charAt} throws {@link RegexTimeoutException} once a deadline has passed. */
    private static final class DeadlineText implements CharSequence {
        private final CharSequence text;
        private final long deadline;
        private int calls;

        DeadlineText(CharSequence text, long deadline) {
            this.text = text;
            this.deadline = deadline;
        }

        @Override
        public char charAt(int index) {
            if ((++calls & 0xFF) == 0 && System.nanoTime() - deadline > 0) {
                throw new RegexTimeoutException();
            }
            return text.charAt(index);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new DeadlineText(text.subSequence(start, end), deadline);
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }

    /** The file became shorter than the size captured at open. */
    private static final class ShrunkException extends Exception {
        private static final long serialVersionUID = 1L;

        ShrunkException() {
            super(null, null, false, false);
        }
    }
}
