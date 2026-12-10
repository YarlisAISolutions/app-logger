/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.qa;

import com.yarlis.applogger.cli.Main;
import com.yarlis.applogger.http.MiniJson;
import com.yarlis.applogger.http.TestServer;
import com.yarlis.applogger.tail.TailOptions;
import com.yarlis.applogger.tail.TailReader;
import com.yarlis.applogger.tail.TailResult;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** QA coverage for behaviour that works today but had no direct test. All pass now. */
public class QaCoverageTest {

    private static final String TOKEN = "s3cret-T0ken-xyz";

    private static TestServer plain(Path dir) throws Exception {
        return TestServer.start(dir, "[server]\nport = 0\n[source:app]\npath = app.log\n"
                + "[source:gone]\npath = nothing-*.log\n", null);
    }

    @Test
    public void rejectsTokenInQueryString() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "x\n");
        try (TestServer s = TestServer.start(dir, "[server]\nport = 0\ntoken = " + TOKEN
                + "\n[source:app]\npath = app.log\n", null)) {
            Assert.eq(401, s.get("/api/v1/sources?token=" + TOKEN).statusCode());
            Assert.eq(401, s.get("/api/v1/sources?access_token=" + TOKEN).statusCode());
            Assert.eq(401, s.get("/api/v1/sources", "Authorization", "Basic " + TOKEN).statusCode());
            Assert.eq(401, s.get("/api/v1/sources", "X-AppLogger-Token", TOKEN + "x").statusCode());
            HttpResponse<String> denied = s.get("/api/v1/sources/nosuch");
            Assert.eq(401, denied.statusCode(), "auth is checked before the source name");
            Assert.isTrue(denied.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Bearer"),
                    "WWW-Authenticate: Bearer");
            Assert.notContains(denied.body(), TOKEN);
            Assert.eq(200, s.get("/api/v1/sources", "Authorization", "bearer " + TOKEN).statusCode());
            Assert.eq(200, s.get("/api/v1/sources", "X-AppLogger-Token", TOKEN).statusCode());
            Assert.eq(200, s.get("/api/v1/health").statusCode());
        }
    }

    @Test
    public void hostHeaderCheckAcceptsOnlyLoopbackNames() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "x\n");
        try (TestServer s = plain(dir)) {
            int port = s.app.port();
            for (String ok : new String[] {"localhost", "LOCALHOST", "127.0.0.1:" + port, "[::1]", "[::1]:" + port}) {
                Assert.eq(200, TestServer.status(s.raw("GET /api/v1/sources HTTP/1.1", "Host: " + ok)), ok);
            }
            for (String bad : new String[] {"evil.com", "evil.com:" + port, "127.0.0.2", "localhost.evil.com",
                    "localhost:abc", "127.0.0.1@evil.com", "2130706433"}) {
                String raw = s.raw("GET /api/v1/sources HTTP/1.1", "Host: " + bad);
                Assert.eq(403, TestServer.status(raw), bad);
                Assert.contains(raw.toLowerCase(java.util.Locale.ROOT), "x-content-type-options: nosniff");
            }
        }
    }

    @Test
    public void rejectsEncodedTraversalOnAssetsAndSources() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "x\n");
        try (TestServer s = plain(dir)) {
            for (String p : new String[] {"/assets/../web/app.js", "/assets/%2e%2e/x", "/assets/%2E%2E%2Fx",
                    "/assets/..%5cx", "/assets/app.js%00.css", "/api/v1/sources/app%2ftext", "/%2e/api/v1/health"}) {
                Assert.eq(400, TestServer.status(s.raw("GET " + p + " HTTP/1.1", "Host: localhost")), p);
            }
            for (String p : new String[] {"/assets/%252e%252e%252fversion.properties", "/assets/sub/app.js",
                    "/assets/version.properties", "/api/v1/sources/%61pp"}) {
                Assert.eq(404, TestServer.status(s.raw("GET " + p + " HTTP/1.1", "Host: localhost")), p);
            }
        }
    }

    @Test
    public void securityHeadersAndAllowOnErrorResponses() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "x\n");
        try (TestServer s = plain(dir)) {
            for (String method : new String[] {"POST", "PUT", "DELETE", "OPTIONS", "TRACE"}) {
                HttpResponse<String> r = s.send(method, "/api/v1/sources/app");
                Assert.eq(405, r.statusCode(), method);
                Assert.eq("GET, HEAD", r.headers().firstValue("Allow").orElse(null), method);
                Assert.eq("nosniff", r.headers().firstValue("X-Content-Type-Options").orElse(null));
                Assert.eq("no-store", r.headers().firstValue("Cache-Control").orElse(null));
                Assert.eq("no-referrer", r.headers().firstValue("Referrer-Policy").orElse(null));
            }
            HttpResponse<String> nf = s.get("/nope");
            Assert.eq(404, nf.statusCode());
            Assert.eq("not_found", MiniJson.object(nf.body()).get("error"));
            Assert.eq("nosniff", nf.headers().firstValue("X-Content-Type-Options").orElse(null));
            HttpResponse<String> html = s.get("/");
            Assert.eq("default-src 'self'; frame-ancestors 'none'",
                    html.headers().firstValue("Content-Security-Policy").orElse(null));
        }
    }

    @Test
    public void headHasContentLengthOfGetButNoBody() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "héllo 😀\n");
        try (TestServer s = plain(dir)) {
            pollOk(s, "app");
            String get = s.raw("GET /api/v1/sources/app/text HTTP/1.1", "Host: localhost");
            String head = s.raw("HEAD /api/v1/sources/app/text HTTP/1.1", "Host: localhost");
            String body = get.substring(get.indexOf("\r\n\r\n") + 4);
            Assert.contains(head.toLowerCase(java.util.Locale.ROOT),
                    "content-length: " + body.getBytes(StandardCharsets.UTF_8).length);
            Assert.isTrue(head.endsWith("\r\n\r\n"), "HEAD must not carry a body: " + head);
        }
    }

    @Test
    public void jsonIsStrictlyValidForHostileLogContent() throws Exception {
        Path dir = Temp.dir();
        byte[] content = ("ctl:\u0001\u001f\u007f end\n\"q\" \\b\n<script>alert(1)</script>\n"
                + "u2028:\u2028 u2029:\u2029 😀\n").getBytes(StandardCharsets.UTF_8);
        byte[] bad = {'b', 'a', 'd', ':', (byte) 0xFF, (byte) 0xED, (byte) 0xA0, (byte) 0x80, '\n'};
        byte[] all = new byte[content.length + bad.length];
        System.arraycopy(content, 0, all, 0, content.length);
        System.arraycopy(bad, 0, all, content.length, bad.length);
        Temp.file(dir, "app.log", all);
        try (TestServer s = plain(dir)) {
            String body = pollOk(s, "app");
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body.getBytes(StandardCharsets.UTF_8)));
            for (char c : body.toCharArray()) {
                Assert.isTrue(c >= 0x20 && c != 0x2028 && c != 0x2029, "raw control char " + (int) c);
            }
            @SuppressWarnings("unchecked")
            List<Object> files = (List<Object>) MiniJson.object(body).get("files");
            @SuppressWarnings("unchecked")
            List<Object> lines = (List<Object>) ((Map<String, Object>) files.get(0)).get("lines");
            Assert.eq("ctl:\u0001\u001f\u007f end", lines.get(0));
            Assert.eq("\"q\" \\b", lines.get(1));
            Assert.eq("<script>alert(1)</script>", lines.get(2));
            Assert.eq("u2028:\u2028 u2029:\u2029 😀", lines.get(3));
            Assert.isTrue(((String) lines.get(4)).startsWith("bad:\uFFFD"), "replacement char: " + lines.get(4));
        }
    }

    @Test
    public void queryParameterValidation() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "one ERROR\ntwo\nthree error\n");
        try (TestServer s = plain(dir)) {
            pollOk(s, "app");
            for (String q : new String[] {"lines=0", "lines=-1", "lines=abc", "lines=201", "lines=",
                    "lines=99999999999", "lines=1&lines=2", "refresh=maybe", "format=xml", "q=" + "a".repeat(201)}) {
                HttpResponse<String> r = s.get("/api/v1/sources/app?" + q);
                Assert.eq(400, r.statusCode(), q);
                Assert.eq("bad_request", MiniJson.object(r.body()).get("error"), q);
            }
            Assert.eq(200, s.get("/api/v1/sources/app?q=" + "a".repeat(200)).statusCode());
            Assert.eq(200, s.get("/api/v1/sources/app?unknown=1").statusCode());
            Map<String, Object> m = MiniJson.object(s.get("/api/v1/sources/app?q=ERROR&lines=1").body());
            Assert.eq(1L, ((Number) m.get("lineCount")).longValue());
            Assert.eq("three error\n", s.get("/api/v1/sources/app?q=error&lines=1&format=text").body());
            Assert.eq("", s.get("/api/v1/sources/app/text?q=.*").body());
        }
    }

    @Test
    public void missingSourceIs200JsonAnd404Text() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "x\n");
        try (TestServer s = plain(dir)) {
            long deadline = System.nanoTime() + 10_000_000_000L;
            Map<String, Object> m;
            do {
                m = MiniJson.object(s.get("/api/v1/sources/gone").body());
                Thread.sleep(20);
            } while ("pending".equals(m.get("status")) && System.nanoTime() < deadline);
            Assert.eq("missing", m.get("status"));
            Assert.eq(List.of(), m.get("files"));
            Assert.eq(404, s.get("/api/v1/sources/gone/text").statusCode());
            Assert.eq(404, s.get("/api/v1/sources/nosuch").statusCode());
        }
    }

    @Test
    public void tailHandlesLineEndingsBomAndUtf16() throws Exception {
        Path dir = Temp.dir();
        Assert.eq(List.of("a", "b", "", "c"), read(Temp.file(dir, "crlf.log", "a\r\nb\r\n\r\nc\r\n"), 10));
        Assert.eq(List.of("a", "b", "c"), read(Temp.file(dir, "nonl.log", "a\nb\nc"), 10));
        Assert.eq(List.of(), read(Temp.file(dir, "empty.log", ""), 10));
        Assert.eq(List.of("first", "second"), read(Temp.file(dir, "bom.log", "\uFEFFfirst\nsecond\n"), 10));
        String text = "first é\r\nsecond 😀\n\nfourth\n";
        List<String> expected = List.of("first é", "second 😀", "", "fourth");
        Path le = Temp.file(dir, "le.log", text, StandardCharsets.UTF_16LE);
        Path leBom = Temp.file(dir, "lebom.log", "\uFEFF" + text, StandardCharsets.UTF_16LE);
        Path be = Temp.file(dir, "be.log", text, StandardCharsets.UTF_16BE);
        Assert.eq(expected, readCs(le, "UTF-16LE"));
        Assert.eq(expected, readCs(leBom, "UTF-16LE"));
        Assert.eq(expected, readCs(leBom, "UTF-16"));
        Assert.eq(expected, readCs(be, "UTF-16"));
        Assert.eq(expected, readCs(be, "UTF-16BE"));
    }

    @Test
    public void hugeSingleLineIsCutAndSparseFileStaysBounded() throws Exception {
        Path dir = Temp.dir();
        Path big = Temp.file(dir, "big.log", "first\n" + "x".repeat(5 * 1024 * 1024) + "\nlast\n");
        List<String> lines = read(big, 3);
        Assert.eq(3, lines.size());
        Assert.eq(8192, lines.get(1).length());
        Assert.isTrue(lines.get(1).endsWith("…"), "cut line ends with ellipsis");
        // 64 MB hole, then a few lines: only the last max-scan-bytes are read
        Path sparse = dir.resolve("sparse.log");
        try (RandomAccessFile raf = new RandomAccessFile(sparse.toFile(), "rw")) {
            raf.setLength(64L * 1024 * 1024);
        }
        Temp.append(sparse, "tail1\ntail2\ntail3\n");
        TailResult r = TailReader.read(sparse, new TailOptions(5, StandardCharsets.UTF_8, 8192, 4L * 1024 * 1024,
                null, null));
        Assert.eq(List.of("tail2", "tail3"), r.lines(), "the partial NUL+tail1 line is discarded");
        Assert.isTrue(r.truncated(), "truncated flag");
    }

    @Test
    public void maxLineLengthNeverSplitsSurrogatePair() throws Exception {
        Path dir = Temp.dir();
        Path f = Temp.file(dir, "m.log", "a".repeat(64) + "\n" + "a".repeat(62) + "😀b\n" + "a".repeat(62) + "😀\n");
        List<String> lines = TailReader.read(f, new TailOptions(10, StandardCharsets.UTF_8, 64, 1 << 20,
                null, null)).lines();
        Assert.eq("a".repeat(64), lines.get(0));
        Assert.eq("a".repeat(62) + "…", lines.get(1));
        Assert.eq("a".repeat(62) + "😀", lines.get(2));
    }

    @Test
    public void includeUsesFindAndExcludeAppliesAfter() throws Exception {
        Path dir = Temp.dir();
        Path f = Temp.file(dir, "f.log", "x ERROR a\nHealthCheck ERROR\nok\nWARN b\n");
        List<String> lines = TailReader.read(f, new TailOptions(10, StandardCharsets.UTF_8, 8192, 1 << 20,
                Pattern.compile("ERROR|WARN"), Pattern.compile("HealthCheck"))).lines();
        Assert.eq(List.of("x ERROR a", "WARN b"), lines);
    }

    @Test
    public void configErrorsReportFileLineAndExit2() throws Exception {
        Path dir = Temp.dir();
        String[][] cases = {
                {"[server]\nport = 70000\n[source:a]\npath = a.log\n", ":2: port"},
                {"[server]\ntoken = short\n[source:a]\npath = a.log\n", ":2: token"},
                {"[source:a]\npath = a.log\npath = b.log\n", ":3: duplicate key"},
                {"[source:a]\npath = ${QA_SURELY_UNSET_VAR_X}\n", ":2: variable"},
                {"[source:a]\npath = a.log\ninterval = 100ms\n", ":3: interval"},
                {"[source:a]\npath = a.log\ninclude = (\n", ":3: include"},
                {"[nope]\n[source:a]\npath = a.log\n", ":1: unknown section"},
                {"\uFEFF[source:a]\r\npath = a.log\r\ncharset = NOPE-9\r\n", ":3: charset"},
        };
        for (String[] c : cases) {
            Path conf = Temp.file(dir, "c.conf", c[0]);
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int rc = Main.execute(new String[] {"check", "--config", conf.toString()},
                    new ByteArrayInputStream(new byte[0]), new PrintStream(new ByteArrayOutputStream()),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            String text = err.toString(StandardCharsets.UTF_8);
            Assert.eq(2, rc, c[0]);
            Assert.contains(text, conf.toString() + c[1]);
            Assert.notContains(text, "short\n");
        }
    }

    @Test
    public void adHocDuplicateBasenamesGetUniqueSourceNames() throws Exception {
        Path dir = Temp.dir();
        Path a = Temp.file(dir, "a/app.log", "from a\n");
        Path b = Temp.file(dir, "b/app.log", "from b\n");
        var config = com.yarlis.applogger.config.AdHocConfig.build(List.of(a.toString(), b.toString()),
                null, null, null, "0", null, dir);
        Assert.eq("app", config.sources().get(0).name());
        Assert.eq("app-2", config.sources().get(1).name());
    }

    @Test
    public void initRefusesToOverwriteWithoutForce() throws Exception {
        Path dir = Temp.dir();
        Path conf = Temp.file(dir, "applogger.conf", "keep me\n");
        int rc = Main.execute(new String[] {"init", "--config", conf.toString()}, new ByteArrayInputStream(new byte[0]),
                new PrintStream(new ByteArrayOutputStream()), new PrintStream(new ByteArrayOutputStream()));
        Assert.isTrue(rc != 0, "must fail");
        Assert.eq("keep me\n", Files.readString(conf));
        rc = Main.execute(new String[] {"init", "--config=" + conf, "--force"}, new ByteArrayInputStream(new byte[0]),
                new PrintStream(new ByteArrayOutputStream()), new PrintStream(new ByteArrayOutputStream()));
        Assert.eq(0, rc);
        Assert.contains(Files.readString(conf), "[source:");
    }

    private static List<String> read(Path f, int n) throws Exception {
        return TailReader.read(f, TailOptions.of(n)).lines();
    }

    private static List<String> readCs(Path f, String cs) throws Exception {
        return TailReader.read(f, new TailOptions(10, java.nio.charset.Charset.forName(cs), 8192, 1 << 20,
                null, null)).lines();
    }

    /** Polls the source until it is scanned and returns its JSON body. */
    private static String pollOk(TestServer s, String name) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (true) {
            String body = s.get("/api/v1/sources/" + name).body();
            if (body.contains("\"status\":\"ok\"") || System.nanoTime() > deadline) {
                return body;
            }
            Thread.sleep(20);
        }
    }
}
