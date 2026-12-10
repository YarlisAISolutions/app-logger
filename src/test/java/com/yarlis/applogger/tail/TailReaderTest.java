/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.regex.Pattern;

public class TailReaderTest {

    /** Chunk sizes that put chunk boundaries everywhere, plus the real default. */
    private static final int[] CHUNKS = {1, 2, 3, 7, 13, 64, TailReader.DEFAULT_CHUNK};

    private final Path dir = Temp.dir();
    private int counter;

    private Path write(byte[] bytes) {
        return Temp.file(dir, "f" + (counter++) + ".log", bytes);
    }

    private Path write(String text) {
        return write(text.getBytes(StandardCharsets.UTF_8));
    }

    private static TailOptions opts(int lines) {
        return TailOptions.of(lines);
    }

    /** Runs the read with every chunk size and checks they all agree with {@code expected}. */
    private static TailResult check(Path file, TailOptions options, List<String> expected, boolean truncated)
            throws IOException {
        TailResult last = null;
        for (int chunk : CHUNKS) {
            TailResult r = new TailReader(chunk).tail(file, options);
            Assert.eq(expected, r.lines(), "chunk " + chunk);
            Assert.eq(truncated, r.truncated(), "truncated, chunk " + chunk);
            last = r;
        }
        return last;
    }

    @Test
    public void emptyFile() throws Exception {
        TailResult r = check(write(""), opts(5), List.of(), false);
        Assert.eq(0L, r.size());
    }

    @Test
    public void basicLinesAndOrder() throws Exception {
        Path f = write("a\nb\nc\n");
        check(f, opts(2), List.of("b", "c"), false);
        check(f, opts(3), List.of("a", "b", "c"), false);
        check(f, opts(10), List.of("a", "b", "c"), false);
        check(f, opts(1), List.of("c"), false);
        Assert.eq(6L, TailReader.read(f, opts(1)).size());
    }

    @Test
    public void lastLineWithoutTerminator() throws Exception {
        check(write("a\nb"), opts(5), List.of("a", "b"), false);
        check(write("only"), opts(5), List.of("only"), false);
        check(write("a\nb"), opts(1), List.of("b"), false);
    }

    @Test
    public void emptyLinesAreKept() throws Exception {
        check(write("\n"), opts(5), List.of(""), false);
        check(write("\n\n"), opts(5), List.of("", ""), false);
        check(write("a\n\nb\n"), opts(5), List.of("a", "", "b"), false);
        check(write("a\n\n\n"), opts(2), List.of("", ""), false);
        check(write("\na"), opts(5), List.of("", "a"), false);
    }

    @Test
    public void crlfIsStripped() throws Exception {
        check(write("a\r\nb\r\n"), opts(5), List.of("a", "b"), false);
        check(write("\r\n"), opts(5), List.of(""), false);
        check(write("a\r\nb"), opts(5), List.of("a", "b"), false);
        check(write("x\ry\r\n"), opts(5), List.of("x\ry"), false);   // only a trailing \r is removed
        check(write("a\r\n\r\nb\r\n"), opts(5), List.of("a", "", "b"), false);
    }

    @Test
    public void lineLongerThanAChunk() throws Exception {
        String longLine = "x".repeat(1000) + "END";
        check(write("first\n" + longLine + "\nlast\n"), opts(3), List.of("first", longLine, "last"), false);
        String huge = "y".repeat(200_000);
        check(write(huge + "\n" + "tail\n"), opts(5), List.of(huge.substring(0, 8191) + "\u2026", "tail"), false);
    }

    @Test
    public void multiByteUtf8AcrossEveryBoundary() throws Exception {
        List<String> lines = List.of("héllo wörld", "€uro ¥en £", "emoji \uD83D\uDE00\uD83C\uDF89 end",
                "日本語のログ行", "mixed ä€😀x");
        Path f = write(String.join("\n", lines) + "\n");
        check(f, opts(10), lines, false);
        check(f, opts(2), lines.subList(3, 5), false);
    }

    @Test
    public void malformedInputIsReplacedNotThrown() throws Exception {
        Path f = write(new byte[] {'a', (byte) 0xFF, 'b', '\n', (byte) 0xE2, (byte) 0x82, '\n', 'o', 'k', '\n'});
        List<String> lines = TailReader.read(f, opts(5)).lines();
        Assert.eq(3, lines.size());
        Assert.eq("a\uFFFDb", lines.get(0));
        Assert.isTrue(lines.get(1).chars().allMatch(c -> c == 0xFFFD) && !lines.get(1).isEmpty(), lines.get(1));
        Assert.eq("ok", lines.get(2));
    }

    @Test
    public void utf8BomIsIgnored() throws Exception {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] text = "first\nsecond\n".getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[bom.length + text.length];
        System.arraycopy(bom, 0, all, 0, 3);
        System.arraycopy(text, 0, all, 3, text.length);
        check(write(all), opts(5), List.of("first", "second"), false);
    }

    @Test
    public void scanLimitDropsThePartialOldestLine() throws Exception {
        // offsets: aaaa=0-3 \n=4 bbbb=5-8 \n=9 cccc=10-13 \n=14
        Path f = write("aaaa\nbbbb\ncccc\n");
        check(f, new TailOptions(10, StandardCharsets.UTF_8, 100, 7, null, null), List.of("cccc"), true);
        // limit falls exactly on a line start: the line is complete and kept
        check(f, new TailOptions(10, StandardCharsets.UTF_8, 100, 10, null, null), List.of("bbbb", "cccc"), true);
        // enough lines inside the limit: not truncated
        check(f, new TailOptions(1, StandardCharsets.UTF_8, 100, 7, null, null), List.of("cccc"), false);
        // limit covers the whole file: never truncated
        check(f, new TailOptions(10, StandardCharsets.UTF_8, 100, 15, null, null),
                List.of("aaaa", "bbbb", "cccc"), false);
        // a single line bigger than the limit
        check(write("z".repeat(100) + "\n"), new TailOptions(3, StandardCharsets.UTF_8, 100, 10, null, null),
                List.of(), true);
    }

    @Test
    public void includeAndExcludeApplyWhileScanning() throws Exception {
        StringBuilder sb = new StringBuilder();
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            String line = (i % 50 == 0 ? "ERROR " : "INFO ") + "event " + i + (i % 100 == 0 ? " HealthCheck" : "");
            sb.append(line).append('\n');
            if (line.startsWith("ERROR") && !line.contains("HealthCheck")) {
                errors.add(line);
            }
        }
        Path f = write(sb.toString());
        TailOptions o = new TailOptions(3, StandardCharsets.UTF_8, 8192, 1 << 20,
                Pattern.compile("ERROR"), Pattern.compile("HealthCheck"));
        check(f, o, errors.subList(errors.size() - 3, errors.size()), false);
        TailOptions all = new TailOptions(100, StandardCharsets.UTF_8, 8192, 1 << 20,
                Pattern.compile("ERROR"), Pattern.compile("HealthCheck"));
        check(f, all, errors, false);
        // include finds anywhere in the line
        TailOptions find = new TailOptions(1, StandardCharsets.UTF_8, 8192, 1 << 20,
                Pattern.compile("event 49\\b"), null);
        check(f, find, List.of("INFO event 49"), false);
    }

    @Test
    public void filtersRespectTheScanLimit() throws Exception {
        StringBuilder sb = new StringBuilder("ERROR old\n");
        for (int i = 0; i < 1000; i++) {
            sb.append("INFO filler line number ").append(i).append('\n');
        }
        TailOptions o = new TailOptions(5, StandardCharsets.UTF_8, 8192, 4096, Pattern.compile("ERROR"), null);
        check(write(sb.toString()), o, List.of(), true);
    }

    @Test
    public void longLinesAreCutWithAnEllipsis() throws Exception {
        String line = "0123456789".repeat(10);
        TailOptions o = new TailOptions(5, StandardCharsets.UTF_8, 64, 1 << 20, null, null);
        TailResult r = check(write(line + "\nshort\n"), o, List.of(line.substring(0, 63) + "\u2026", "short"), false);
        Assert.eq(64, r.lines().get(0).length());
        // exactly max is not cut
        String exact = "e".repeat(64);
        check(write(exact + "\n"), o, List.of(exact), false);
        // a surrogate pair at the cut point is not split
        String emoji = "a".repeat(62) + "\uD83D\uDE00" + "zzzz";
        List<String> cut = TailReader.read(write(emoji + "\n"), o).lines();
        Assert.eq("a".repeat(62) + "\u2026", cut.get(0));
        // filters see the cut line
        TailOptions filtered = new TailOptions(5, StandardCharsets.UTF_8, 64, 1 << 20, Pattern.compile("TAIL"), null);
        check(write("x".repeat(200) + "TAIL\n"), filtered, List.of(), false);
    }

    @Test
    public void giantSingleLineUsesBoundedMemory() throws Exception {
        byte[] big = new byte[6 * 1024 * 1024];
        Arrays.fill(big, (byte) 'q');
        big[big.length - 1] = '\n';
        Path f = write(big);
        TailOptions o = new TailOptions(2, StandardCharsets.UTF_8, 100, 16L * 1024 * 1024, null, null);
        for (int chunk : new int[] {7, 4096, TailReader.DEFAULT_CHUNK}) {
            List<String> lines = new TailReader(chunk).tail(f, o).lines();
            Assert.eq(List.of("q".repeat(99) + "\u2026"), lines, "chunk " + chunk);
        }
    }

    @Test
    public void otherAsciiCompatibleCharsets() throws Exception {
        Path latin1 = write(new byte[] {'c', 'a', 'f', (byte) 0xE9, '\n', 'n', (byte) 0xE4, 'h', '\n'});
        check(latin1, new TailOptions(5, StandardCharsets.ISO_8859_1, 100, 1 << 20, null, null),
                List.of("café", "näh"), false);
        Charset cp1252 = Charset.forName("windows-1252");
        Path win = write("€ price\r\nnext\r\n".getBytes(cp1252));
        check(win, new TailOptions(5, cp1252, 100, 1 << 20, null, null), List.of("€ price", "next"), false);
        Assert.isTrue(TailReader.isAsciiCompatible(StandardCharsets.UTF_8), "utf-8");
        Assert.isTrue(TailReader.isAsciiCompatible(StandardCharsets.US_ASCII), "ascii");
        Assert.isTrue(TailReader.isAsciiCompatible(cp1252), "cp1252");
        Assert.isFalse(TailReader.isAsciiCompatible(StandardCharsets.UTF_16LE), "utf-16le");
        Assert.isFalse(TailReader.isAsciiCompatible(StandardCharsets.UTF_16), "utf-16");
        Assert.isFalse(TailReader.isAsciiCompatible(Charset.forName("UTF-32")), "utf-32");
    }

    @Test
    public void utf16AndUtf32UseTheSlowPath() throws Exception {
        List<String> lines = List.of("first ü", "second \uD83D\uDE00", "", "third");
        String text = String.join("\r\n", lines) + "\r\n";
        for (String name : new String[] {"UTF-16LE", "UTF-16BE", "UTF-16", "UTF-32", "UTF-32LE", "UTF-32BE"}) {
            Charset cs = Charset.forName(name);
            Path f = write(text.getBytes(cs));     // "UTF-16" writes a big-endian BOM
            check(f, new TailOptions(10, cs, 100, 1 << 20, null, null), lines, false);
            check(f, new TailOptions(2, cs, 100, 1 << 20, null, null), lines.subList(2, 4), false);
        }
        // UTF-16 with a little-endian BOM, read with the BOM-detecting charset name
        ByteArrayOutputStream le = new ByteArrayOutputStream();
        le.write(0xFF);
        le.write(0xFE);
        le.write(text.getBytes(StandardCharsets.UTF_16LE));
        check(write(le.toByteArray()), new TailOptions(10, StandardCharsets.UTF_16, 100, 1 << 20, null, null),
                lines, false);
    }

    @Test
    public void utf16ScanLimitAlignsAndTruncates() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            sb.append("line ").append(i).append('\n');
        }
        Path f = write(sb.toString().getBytes(StandardCharsets.UTF_16LE));
        // an odd limit forces alignment
        TailOptions o = new TailOptions(5000, StandardCharsets.UTF_16LE, 100, 4097, null, null);
        TailResult r = TailReader.read(f, o);
        Assert.isTrue(r.truncated(), "truncated");
        Assert.eq("line 1999", r.lines().get(r.lines().size() - 1));
        for (String line : r.lines()) {
            Assert.isTrue(line.matches("line \\d+"), "clean line: " + line);
        }
        Assert.isTrue(r.lines().size() > 100 && r.lines().size() < 400, "about 4 KB of lines: " + r.lines().size());
        // include filter on the slow path
        TailOptions inc = new TailOptions(2, StandardCharsets.UTF_16LE, 100, 1 << 20, Pattern.compile("7$"), null);
        Assert.eq(List.of("line 1987", "line 1997"), TailReader.read(f, inc).lines());
    }

    @Test
    public void ebcdicUsesTheSlowPathIfAvailable() throws Exception {
        Assume.that(Charset.isSupported("IBM037"), "IBM037 not available (jdk.charsets)");
        Charset ebcdic = Charset.forName("IBM037");
        Assert.isFalse(TailReader.isAsciiCompatible(ebcdic), "EBCDIC is not ASCII-compatible");
        Path f = write("HELLO\nWORLD\n".getBytes(ebcdic));
        check(f, new TailOptions(5, ebcdic, 100, 1 << 20, null, null), List.of("HELLO", "WORLD"), false);
    }

    @Test
    public void multiMegabyteFile() throws Exception {
        StringBuilder sb = new StringBuilder(8 * 1024 * 1024);
        int count = 150_000;
        for (int i = 0; i < count; i++) {
            sb.append("2026-12-09T23:40:00.000Z INFO  [worker-").append(i % 17).append("] request ")
                    .append(i).append(" served in ").append(i % 997).append(" ms ü\n");
        }
        Path f = write(sb.toString());
        Assert.isTrue(Files.size(f) > 5 * 1024 * 1024, "file is several MB: " + Files.size(f));
        long t0 = System.nanoTime();
        TailResult r = TailReader.read(f, opts(10_000));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Assert.eq(10_000, r.lines().size());
        Assert.contains(r.lines().get(0), "request " + (count - 10_000) + " ");
        Assert.contains(r.lines().get(9_999), "request " + (count - 1) + " ");
        Assert.isFalse(r.truncated(), "not truncated");
        Assert.isTrue(ms < 5000, "fast enough: " + ms + " ms");
        // tiny chunks on the same big file
        TailResult small = new TailReader(7).tail(f, opts(50));
        Assert.eq(r.lines().subList(9_950, 10_000), small.lines());
        // the 16 MB default limit is not reached; a smaller limit is
        TailResult limited = TailReader.read(f,
                new TailOptions(10_000, StandardCharsets.UTF_8, 8192, 64 * 1024, null, null));
        Assert.isTrue(limited.truncated(), "limited read is truncated");
        Assert.eq(r.lines().get(9_999), limited.lines().get(limited.lines().size() - 1));
    }

    @Test
    public void randomContentMatchesAReferenceImplementation() throws Exception {
        Random random = new Random(20261209L);
        String[] atoms = {"a", "b", "Z", " ", "\r", "\n", "\n", "\n", "\r\n", "é", "€", "\uD83D\uDE00", "日", "ERROR",
                "\t", "x"};
        for (int round = 0; round < 60; round++) {
            StringBuilder sb = new StringBuilder();
            int length = random.nextInt(300);
            for (int i = 0; i < length; i++) {
                sb.append(atoms[random.nextInt(atoms.length)]);
            }
            String content = sb.toString();
            int lines = 1 + random.nextInt(12);
            int maxLen = 2 + random.nextInt(20);
            Pattern include = random.nextInt(4) == 0 ? Pattern.compile("ERROR|a") : null;
            TailOptions o = new TailOptions(lines, StandardCharsets.UTF_8, maxLen, 1 << 20, include, null);
            List<String> expected = reference(content, o);
            Path f = write(content);
            for (int chunk : CHUNKS) {
                Assert.eq(expected, new TailReader(chunk).tail(f, o).lines(),
                        "round " + round + ", chunk " + chunk + ", content " + escape(content));
            }
        }
    }

    /** Straightforward whole-file implementation of the same rules. */
    private static List<String> reference(String content, TailOptions o) {
        List<String> all = new ArrayList<>(Arrays.asList(content.split("\n", -1)));
        if (content.isEmpty()) {
            all.clear();
        } else if (content.endsWith("\n")) {
            all.remove(all.size() - 1);
        }
        List<String> kept = new ArrayList<>();
        for (String line : all) {
            String l = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            l = TailReader.cut(l, o.maxLineLength());
            if (o.accepts(l)) {
                kept.add(l);
            }
        }
        return kept.subList(Math.max(0, kept.size() - o.lines()), kept.size());
    }

    private static String escape(String s) {
        return s.replace("\r", "\\r").replace("\n", "\\n");
    }

    @Test
    public void fileShrinkingWhileReadIsReReadFromTheNewEnd() throws Exception {
        Path f = write("old 1\nold 2\nold 3\nold 4\n");
        TailReader reader = new TailReader(4, (size, attempt) -> {
            if (attempt == 1) {
                try (FileChannel ch = FileChannel.open(f, StandardOpenOption.WRITE)) {
                    ch.truncate(0);
                    ch.write(java.nio.ByteBuffer.wrap("new\n".getBytes(StandardCharsets.UTF_8)));
                }
            }
        });
        TailResult r = reader.tail(f, opts(10));
        Assert.eq(List.of("new"), r.lines());
        Assert.eq(4L, r.size());
    }

    @Test
    public void fileThatKeepsShrinkingFailsCleanly() throws Exception {
        Path f = write("x".repeat(1000) + "\n");
        TailReader reader = new TailReader(16, (size, attempt) -> {
            try (FileChannel ch = FileChannel.open(f, StandardOpenOption.WRITE)) {
                ch.truncate(Math.max(0, size / 2));
            }
        });
        IOException e = Assert.throwsType(IOException.class, () -> reader.tail(f, opts(10)));
        Assert.contains(e.getMessage(), "shrinking");
    }

    @Test
    public void growingFileIsReadUpToTheCapturedSize() throws Exception {
        Path f = write("one\ntwo\n");
        TailReader reader = new TailReader(3, (size, attempt) -> Temp.append(f, "three\n"));
        TailResult r = reader.tail(f, opts(10));
        Assert.eq(List.of("one", "two"), r.lines());
        Assert.eq(8L, r.size());
    }

    @Test
    public void missingFileThrows() {
        Assert.throwsType(java.nio.file.NoSuchFileException.class,
                () -> TailReader.read(dir.resolve("absent.log"), opts(1)));
    }

    @Test
    public void optionsAreValidated() {
        Assert.throwsType(IllegalArgumentException.class, () -> TailOptions.of(0));
        Assert.throwsType(IllegalArgumentException.class,
                () -> new TailOptions(1, null, 1, 10, null, null));
        Assert.throwsType(IllegalArgumentException.class,
                () -> new TailOptions(1, null, 10, 0, null, null));
        Assert.throwsType(IllegalArgumentException.class, () -> new TailReader(0));
        Assert.eq(StandardCharsets.UTF_8, new TailOptions(1, null, 10, 10, null, null).charset());
    }
}
