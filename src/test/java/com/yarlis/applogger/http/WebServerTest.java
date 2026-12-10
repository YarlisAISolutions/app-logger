/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

import com.yarlis.applogger.App;
import com.yarlis.applogger.Version;
import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigParser;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public class WebServerTest {

    private static final String TOKEN = "correct-horse-battery";

    private final Path dir = Temp.dir();
    private final Map<String, String> assets = new HashMap<>();
    private final Function<String, InputStream> loader = name -> {
        String content = assets.get(name);
        return content == null ? null : new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    };

    private TestServer start(String server, String sources) throws Exception {
        String text = "[server]\nport = 0\n" + server + "\n[log]\nlevel = warn\n" + sources;
        return TestServer.start(dir, text, loader);
    }

    /** A server bound to another loopback address must accept requests that name that address. */
    @Test
    public void boundToAnotherLoopbackAddressAcceptsItsOwnHostHeader() throws Exception {
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.2"))) {
            probe.getLocalPort();
        } catch (java.io.IOException e) {
            com.yarlis.applogger.testkit.Assume.skip("127.0.0.2 is not configured on this machine: " + e);
        }
        Temp.file(dir, "app.log", "one\n");
        try (TestServer s = start("host = 127.0.0.2", "[source:app]\npath = app.log\ninterval = 1h\n")) {
            int port = s.app.port();
            java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
            java.net.http.HttpRequest own = java.net.http.HttpRequest.newBuilder(
                    java.net.URI.create("http://127.0.0.2:" + port + "/api/v1/health")).build();
            Assert.eq(200, client.send(own, HttpResponse.BodyHandlers.ofString()).statusCode(),
                    "Host: 127.0.0.2 on a server bound to 127.0.0.2");
            // A foreign name is still refused (DNS-rebinding defence).
            try (java.net.Socket socket = new java.net.Socket("127.0.0.2", port)) {
                socket.setSoTimeout(5000);
                socket.getOutputStream().write(("GET /api/v1/health HTTP/1.1\r\nHost: evil.example:" + port
                        + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                socket.getOutputStream().flush();
                String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                Assert.isTrue(response.startsWith("HTTP/1.1 403"), "foreign Host must be 403: " + response);
                Assert.contains(response, "Host header must be localhost, 127.0.0.1, [::1] or 127.0.0.2");
            }
        }
    }

    private TestServer startDefault() throws Exception {
        Temp.file(dir, "app.log", "alpha one\nBeta two\ngamma three\nERROR four\ndelta five\n");
        return start("", "[source:app]\nlabel = My App\npath = app.log\nlines = 4\ninterval = 1h\n"
                + "[source:missing]\npath = nothing-here.log\ninterval = 1h\n");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> files(Map<String, Object> snapshot) {
        return (List<Map<String, Object>>) snapshot.get("files");
    }

    @SuppressWarnings("unchecked")
    private static List<String> lines(Map<String, Object> snapshot, int file) {
        return (List<String>) files(snapshot).get(file).get("lines");
    }

    private static void assertSecurityHeaders(HttpResponse<String> r) {
        Assert.eq("nosniff", r.headers().firstValue("X-Content-Type-Options").orElse(null), "nosniff");
        Assert.eq("no-store", r.headers().firstValue("Cache-Control").orElse(null), "no-store");
        Assert.eq("no-referrer", r.headers().firstValue("Referrer-Policy").orElse(null), "referrer");
    }

    private static void assertError(HttpResponse<String> r, int status, String code) {
        Assert.eq(status, r.statusCode(), "status for " + r.uri() + ": " + r.body());
        Assert.eq("application/json; charset=utf-8", r.headers().firstValue("Content-Type").orElse(null));
        Map<String, Object> body = TestServer.json(r);
        Assert.eq(code, body.get("error"));
        Assert.isTrue(body.get("message") instanceof String, "message");
        assertSecurityHeaders(r);
    }

    @Test
    public void health() throws Exception {
        try (TestServer s = startDefault()) {
            HttpResponse<String> r = s.get("/api/v1/health");
            Assert.eq(200, r.statusCode());
            Assert.eq("application/json; charset=utf-8", r.headers().firstValue("Content-Type").orElseThrow());
            Assert.eq(Map.of("status", "UP", "version", Version.get()), TestServer.json(r));
            assertSecurityHeaders(r);
            Assert.isTrue(r.headers().firstValue("Access-Control-Allow-Origin").isEmpty(), "no CORS by default");
        }
    }

    @Test
    public void info() throws Exception {
        try (TestServer s = startDefault()) {
            Map<String, Object> info = TestServer.json(s.get("/api/v1/info"));
            Assert.eq("App Logger", info.get("name"));
            Assert.eq(Version.get(), info.get("version"));
            Assert.notNull(info.get("startedAt"), "startedAt");
            Assert.isTrue(((Long) info.get("uptimeSeconds")) >= 0, "uptime");
            Assert.contains((String) info.get("java"), System.getProperty("java.version"));
            Assert.notNull(info.get("os"), "os");
            Assert.eq(ProcessHandle.current().pid(), info.get("pid"));
            Assert.eq(dir.resolve("applogger.conf").toString(), info.get("configFile"));
            Assert.eq(2L, info.get("sourceCount"));
            Assert.eq(false, info.get("authRequired"));
        }
    }

    @Test
    public void sourcesListsSummariesInConfigOrder() throws Exception {
        try (TestServer s = startDefault()) {
            s.get("/api/v1/sources/app?refresh=true");
            HttpResponse<String> r = s.get("/api/v1/sources");
            Assert.eq(200, r.statusCode());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> list = (List<Map<String, Object>>) TestServer.json(r).get("sources");
            Assert.eq(2, list.size());
            Map<String, Object> app = list.get(0);
            Assert.eq(List.of("name", "label", "path", "status", "error", "scannedAt", "nextScanAt", "scanDurationMs",
                    "intervalMs", "linesRequested", "fileCount", "lineCount"), List.copyOf(app.keySet()));
            Assert.eq("app", app.get("name"));
            Assert.eq("My App", app.get("label"));
            Assert.eq("app.log", app.get("path"));
            Assert.eq("ok", app.get("status"));
            Assert.eq(3_600_000L, app.get("intervalMs"));
            Assert.eq(4L, app.get("linesRequested"));
            Assert.eq(1L, app.get("fileCount"));
            Assert.eq(4L, app.get("lineCount"));
            Assert.eq("missing", list.get(1).get("name"));
        }
    }

    @Test
    public void fullSnapshot() throws Exception {
        try (TestServer s = startDefault()) {
            HttpResponse<String> r = s.get("/api/v1/sources/app?refresh=true");
            Assert.eq(200, r.statusCode());
            Map<String, Object> snap = TestServer.json(r);
            Assert.eq("ok", snap.get("status"));
            Assert.isNull(snap.get("error"), "error");
            Assert.isTrue(((String) snap.get("scannedAt")).endsWith("Z"), "UTC timestamp");
            Map<String, Object> file = files(snap).get(0);
            Assert.eq(List.of("file", "size", "modifiedAt", "lineCount", "truncated", "error", "lines"),
                    List.copyOf(file.keySet()));
            Assert.eq(dir.resolve("app.log").toString(), file.get("file"));
            Assert.eq(53L, file.get("size"));
            Assert.eq(4L, file.get("lineCount"));
            Assert.eq(false, file.get("truncated"));
            Assert.eq(List.of("Beta two", "gamma three", "ERROR four", "delta five"), lines(snap, 0));
        }
    }

    @Test
    public void missingSourceAnswers200WithStatusMissing() throws Exception {
        try (TestServer s = startDefault()) {
            Map<String, Object> snap = TestServer.json(s.get("/api/v1/sources/missing?refresh=true"));
            Assert.eq("missing", snap.get("status"));
            Assert.eq(List.of(), snap.get("files"));
            Assert.eq(0L, snap.get("fileCount"));
            HttpResponse<String> text = s.get("/api/v1/sources/missing/text");
            Assert.eq(404, text.statusCode());
            Assert.eq("text/plain; charset=utf-8", text.headers().firstValue("Content-Type").orElseThrow());
            Assert.contains(text.body(), "no file matches nothing-here.log");
            Assert.isTrue(text.body().endsWith("\n") && text.body().indexOf('\n') == text.body().length() - 1,
                    "one line: " + text.body());
        }
    }

    @Test
    public void linesParameter() throws Exception {
        try (TestServer s = startDefault()) {
            Map<String, Object> snap = TestServer.json(s.get("/api/v1/sources/app?refresh=true&lines=2"));
            Assert.eq(List.of("ERROR four", "delta five"), lines(snap, 0));
            Assert.eq(2L, snap.get("lineCount"));
            Assert.eq(2L, files(snap).get(0).get("lineCount"));
            Assert.eq(2L, snap.get("linesRequested"));
            Assert.eq(4, lines(TestServer.json(s.get("/api/v1/sources/app?lines=4")), 0).size());
            assertError(s.get("/api/v1/sources/app?lines=5"), 400, "bad_request");
            assertError(s.get("/api/v1/sources/app?lines=0"), 400, "bad_request");
            assertError(s.get("/api/v1/sources/app?lines=-1"), 400, "bad_request");
            assertError(s.get("/api/v1/sources/app?lines=two"), 400, "bad_request");
            assertError(s.get("/api/v1/sources/app?lines="), 400, "bad_request");
            assertError(s.get("/api/v1/sources/app?lines=1&lines=2"), 400, "bad_request");
            assertError(s.get("/api/v1/sources/app/text?lines=x"), 400, "bad_request");
        }
    }

    @Test
    public void queryParameter() throws Exception {
        try (TestServer s = startDefault()) {
            s.get("/api/v1/sources/app?refresh=true");
            Assert.eq(List.of("Beta two"), lines(TestServer.json(s.get("/api/v1/sources/app?q=BETA")), 0));
            Assert.eq(List.of("ERROR four"), lines(TestServer.json(s.get("/api/v1/sources/app?q=r%20f")), 0));
            Assert.eq(List.of("ERROR four"), lines(TestServer.json(s.get("/api/v1/sources/app?q=r+f")), 0));
            Assert.eq(List.of(), lines(TestServer.json(s.get("/api/v1/sources/app?q=b.ta")), 0), "not a regex");
            // q is applied before lines
            Assert.eq(List.of("delta five"),
                    lines(TestServer.json(s.get("/api/v1/sources/app?q=e&lines=1")), 0));
            Assert.eq(List.of("gamma three", "delta five"),
                    lines(TestServer.json(s.get("/api/v1/sources/app?q=a%20&lines=2")), 0));
            Map<String, Object> empty = TestServer.json(s.get("/api/v1/sources/app?q="));
            Assert.eq(4, lines(empty, 0).size());
            Assert.eq(200, s.get("/api/v1/sources/app?q=" + "x".repeat(200)).statusCode());
            assertError(s.get("/api/v1/sources/app?q=" + "x".repeat(201)), 400, "bad_request");
            String malformed = s.raw("GET /api/v1/sources/app?q=%zz HTTP/1.1");
            Assert.eq(400, TestServer.status(malformed));
            Assert.eq(200, s.get("/api/v1/sources/app?unknown=1").statusCode());
        }
    }

    @Test
    public void refreshMakesAppendedLinesVisibleImmediately() throws Exception {
        try (TestServer s = startDefault()) {
            s.get("/api/v1/sources/app?refresh=true");
            Temp.append(dir.resolve("app.log"), "epsilon six\n");
            Thread.sleep(1100);   // past the refresh rate limit
            Map<String, Object> cached = TestServer.json(s.get("/api/v1/sources/app"));
            Assert.eq("delta five", lines(cached, 0).get(3), "interval is 1h: not rescanned yet");
            Map<String, Object> fresh = TestServer.json(s.get("/api/v1/sources/app?refresh=true"));
            Assert.eq("epsilon six", lines(fresh, 0).get(3));
            Assert.eq(200, s.get("/api/v1/sources/app?refresh=false").statusCode());
            Assert.eq(200, s.get("/api/v1/sources/app?refresh=1").statusCode());
            assertError(s.get("/api/v1/sources/app?refresh=maybe"), 400, "bad_request");
        }
    }

    @Test
    public void textFormat() throws Exception {
        try (TestServer s = startDefault()) {
            s.get("/api/v1/sources/app?refresh=true");
            HttpResponse<String> text = s.get("/api/v1/sources/app/text");
            Assert.eq(200, text.statusCode());
            Assert.eq("text/plain; charset=utf-8", text.headers().firstValue("Content-Type").orElseThrow());
            Assert.eq("Beta two\ngamma three\nERROR four\ndelta five\n", text.body());
            assertSecurityHeaders(text);
            Assert.eq(text.body(), s.get("/api/v1/sources/app?format=text").body());
            Assert.eq(text.body(), s.get("/api/v1/sources/app?format=TEXT").body());
            Assert.eq("ERROR four\n", s.get("/api/v1/sources/app/text?q=error").body());
            Assert.eq("", s.get("/api/v1/sources/app/text?q=nomatch").body());
            Assert.eq(200, s.get("/api/v1/sources/app/text?q=nomatch").statusCode());
            Assert.eq(200, s.get("/api/v1/sources/app?format=json").statusCode());
            assertError(s.get("/api/v1/sources/app?format=xml"), 400, "bad_request");
        }
    }

    @Test
    public void textFormatWithSeveralFiles() throws Exception {
        Path a = Temp.file(dir, "logs/a.log", "a1\na2\n");
        Path b = Temp.file(dir, "logs/b.log", "b1\n");
        java.nio.file.Files.setLastModifiedTime(a, java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L));
        try (TestServer s = start("", "[source:multi]\npath = logs/*.log\nmatch = all\ninterval = 1h\n")) {
            Map<String, Object> snap = TestServer.json(s.get("/api/v1/sources/multi?refresh=true"));
            Assert.eq(2L, snap.get("fileCount"));
            Assert.eq(3L, snap.get("lineCount"));
            String text = s.get("/api/v1/sources/multi/text").body();
            Assert.eq("==> " + b + " <==\nb1\n\n==> " + a + " <==\na1\na2\n", text);
        }
    }

    @Test
    public void errorSourceText() throws Exception {
        java.nio.file.Files.createDirectories(dir.resolve("dir.log"));
        try (TestServer s = start("", "[source:broken]\npath = dir.log\ninterval = 1h\n")) {
            Map<String, Object> snap = TestServer.json(s.get("/api/v1/sources/broken?refresh=true"));
            Assert.eq("error", snap.get("status"));
            Assert.contains((String) snap.get("error"), "not a regular file");
            HttpResponse<String> text = s.get("/api/v1/sources/broken/text");
            Assert.eq(500, text.statusCode());
            Assert.contains(text.body(), "not a regular file");
        }
    }

    @Test
    public void unknownSourcesAndRoutesAre404() throws Exception {
        try (TestServer s = startDefault()) {
            assertError(s.get("/api/v1/sources/nope"), 404, "not_found");
            assertError(s.get("/api/v1/sources/nope/text"), 404, "not_found");
            assertError(s.get("/api/v1/sources/APP"), 404, "not_found");
            assertError(s.get("/api/v1/sources/"), 404, "not_found");
            assertError(s.get("/api/v1/sources/app/other"), 404, "not_found");
            assertError(s.get("/api/v1/sources/bad%20name"), 404, "not_found");
            assertError(s.get("/api/v2/health"), 404, "not_found");
            assertError(s.get("/nothing"), 404, "not_found");
        }
    }

    @Test
    public void methodsOtherThanGetAndHeadAre405() throws Exception {
        try (TestServer s = startDefault()) {
            for (String method : new String[] {"POST", "PUT", "DELETE", "PATCH", "OPTIONS"}) {
                HttpResponse<String> r = s.send(method, "/api/v1/health");
                assertError(r, 405, "method_not_allowed");
                Assert.eq("GET, HEAD", r.headers().firstValue("Allow").orElse(null), method);
            }
            assertError(s.send("POST", "/no/such/route"), 405, "method_not_allowed");
        }
    }

    @Test
    public void headMirrorsGetWithoutABody() throws Exception {
        try (TestServer s = startDefault()) {
            s.get("/api/v1/sources/app?refresh=true");
            for (String path : new String[] {"/api/v1/health", "/api/v1/sources/app", "/api/v1/sources/app/text",
                    "/api/v1/sources/nope"}) {
                HttpResponse<String> get = s.get(path);
                HttpResponse<String> head = s.send("HEAD", path);
                Assert.eq(get.statusCode(), head.statusCode(), path);
                Assert.eq("", head.body(), path);
                Assert.eq(String.valueOf(get.body().getBytes(StandardCharsets.UTF_8).length),
                        head.headers().firstValue("Content-Length").orElse(null), "Content-Length of " + path);
                Assert.eq(get.headers().firstValue("Content-Type"), head.headers().firstValue("Content-Type"), path);
                assertSecurityHeaders(head);
            }
            String raw = s.raw("HEAD /api/v1/health HTTP/1.1");
            Assert.eq(200, TestServer.status(raw));
            Assert.isTrue(raw.endsWith("\r\n\r\n"), "no body after the headers: " + raw);
        }
    }

    @Test
    public void corsAndOptions() throws Exception {
        Temp.file(dir, "app.log", "x\n");
        try (TestServer s = start("cors-origin = https://dash.example.com\ntoken = " + TOKEN,
                "[source:app]\npath = app.log\ninterval = 1h\n")) {
            HttpResponse<String> options = s.send("OPTIONS", "/api/v1/sources/app");
            Assert.eq(204, options.statusCode());
            Assert.eq("https://dash.example.com",
                    options.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
            Assert.contains(options.headers().firstValue("Access-Control-Allow-Methods").orElse(""), "GET");
            Assert.contains(options.headers().firstValue("Access-Control-Allow-Headers").orElse(""),
                    "Authorization");
            Assert.contains(options.headers().firstValue("Access-Control-Allow-Headers").orElse(""),
                    "X-AppLogger-Token");
            HttpResponse<String> get = s.get("/api/v1/health");
            Assert.eq("https://dash.example.com", get.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
            HttpResponse<String> post = s.send("POST", "/api/v1/health");
            Assert.eq(405, post.statusCode());
            Assert.eq("GET, HEAD, OPTIONS", post.headers().firstValue("Allow").orElse(null));
        }
    }

    @Test
    public void tokenAuthentication() throws Exception {
        Temp.file(dir, "app.log", "secret line\n");
        try (TestServer s = start("token = " + TOKEN, "[source:app]\npath = app.log\ninterval = 1h\n")) {
            for (String path : new String[] {"/api/v1/info", "/api/v1/sources", "/api/v1/sources/app",
                    "/api/v1/sources/app/text", "/api/v1/sources/does-not-exist"}) {
                HttpResponse<String> r = s.get(path);
                assertError(r, 401, "unauthorized");
                Assert.contains(r.headers().firstValue("WWW-Authenticate").orElse(""), "Bearer");
                assertError(s.get(path, "Authorization", "Bearer wrong-token-value"), 401, "unauthorized");
                assertError(s.get(path, "X-AppLogger-Token", TOKEN + "x"), 401, "unauthorized");
                assertError(s.get(path, "Authorization", "Basic " + TOKEN), 401, "unauthorized");
                assertError(s.get(path + "?token=" + TOKEN), 401, "unauthorized");
            }
            Assert.eq(200, s.get("/api/v1/sources/app", "Authorization", "Bearer " + TOKEN).statusCode());
            Assert.eq(200, s.get("/api/v1/sources/app", "Authorization", "bearer " + TOKEN).statusCode());
            Assert.eq(200, s.get("/api/v1/sources/app", "X-AppLogger-Token", TOKEN).statusCode());
            Assert.eq(200, s.get("/api/v1/sources/app/text", "X-AppLogger-Token", TOKEN).statusCode());
            Assert.eq(true, TestServer.json(s.get("/api/v1/info", "X-AppLogger-Token", TOKEN)).get("authRequired"));
            assertError(s.get("/api/v1/sources/does-not-exist", "X-AppLogger-Token", TOKEN), 404, "not_found");
            // open routes stay open
            Assert.eq(200, s.get("/api/v1/health").statusCode());
            assets.put("index.html", "<html></html>");
            Assert.eq(200, s.get("/").statusCode());
            // with a token, the Host check is not needed
            Assert.eq(200, TestServer.status(s.raw("GET /api/v1/health HTTP/1.1", "Host: logs.example.com")));
        }
    }

    @Test
    public void hostHeaderCheckWithoutToken() throws Exception {
        try (TestServer s = startDefault()) {
            int port = s.app.port();
            for (String host : new String[] {"localhost", "localhost:" + port, "LOCALHOST:" + port, "127.0.0.1",
                    "127.0.0.1:" + port, "[::1]", "[::1]:" + port}) {
                Assert.eq(200, TestServer.status(s.raw("GET /api/v1/health HTTP/1.1", "Host: " + host)), host);
            }
            for (String host : new String[] {"evil.example.com", "evil.example.com:" + port, "localhost.evil.com",
                    "127.0.0.1.nip.io", "[::2]", "localhost:abc", "10.0.0.1"}) {
                String r = s.raw("GET /api/v1/health HTTP/1.1", "Host: " + host);
                Assert.eq(403, TestServer.status(r), host);
                Assert.contains(r, "\"error\":\"forbidden\"");
            }
        }
    }

    @Test
    public void pathSanitising() throws Exception {
        assets.put("app.css", "body{}");
        try (TestServer s = startDefault()) {
            for (String path : new String[] {"/assets/..%2fsecret", "/assets/%2e%2e/x", "/assets/a..b.css",
                    "/api/v1/sources/..", "/assets/x%5cy", "/assets/a%00.css", "/assets/%2E%2E",
                    "/api/v1/sources/app/../app"}) {
                String r = s.raw("GET " + path + " HTTP/1.1");
                Assert.eq(400, TestServer.status(r), path);
                Assert.contains(r, "\"error\":\"bad_request\"");
            }
            Assert.eq(200, TestServer.status(s.raw("GET /assets/app.css HTTP/1.1")));
            // a raw backslash is not even a valid URI; whoever rejects it, it must be a 400
            Assert.eq(400, TestServer.status(s.raw("GET /assets/..\\x HTTP/1.1")));
        }
        Assert.isTrue(WebServer.isUnsafe("/a\0b"), "NUL");
        Assert.isFalse(WebServer.isUnsafe("/assets/app.min.js"), "single dots are fine");
    }

    @Test
    public void staticAssetsAndDashboard() throws Exception {
        assets.put("index.html", "<!doctype html><title>App Logger</title>");
        assets.put("app.css", "body{}");
        assets.put("app.js", "console.log(1)");
        assets.put("logo.svg", "<svg/>");
        assets.put("data.json", "{}");
        assets.put("font.woff2", "w");
        assets.put("notes.txt", "t");
        assets.put("blob.bin", "b");
        try (TestServer s = startDefault()) {
            HttpResponse<String> index = s.get("/");
            Assert.eq(200, index.statusCode());
            Assert.eq("text/html; charset=utf-8", index.headers().firstValue("Content-Type").orElseThrow());
            Assert.eq("default-src 'self'; frame-ancestors 'none'",
                    index.headers().firstValue("Content-Security-Policy").orElse(null));
            Assert.eq(assets.get("index.html"), index.body());
            assertSecurityHeaders(index);
            Assert.eq(index.body(), s.get("/index.html").body());
            Assert.eq("default-src 'self'; frame-ancestors 'none'",
                    s.get("/index.html").headers().firstValue("Content-Security-Policy").orElse(null));

            Map<String, String> types = Map.of(
                    "app.css", "text/css; charset=utf-8",
                    "app.js", "text/javascript; charset=utf-8",
                    "logo.svg", "image/svg+xml",
                    "data.json", "application/json; charset=utf-8",
                    "font.woff2", "font/woff2",
                    "notes.txt", "text/plain; charset=utf-8",
                    "blob.bin", "application/octet-stream");
            for (Map.Entry<String, String> e : types.entrySet()) {
                HttpResponse<String> r = s.get("/assets/" + e.getKey());
                Assert.eq(200, r.statusCode(), e.getKey());
                Assert.eq(e.getValue(), r.headers().firstValue("Content-Type").orElse(null), e.getKey());
                Assert.eq(assets.get(e.getKey()), r.body());
                assertSecurityHeaders(r);
            }
            assertError(s.get("/assets/missing.css"), 404, "not_found");
            assertError(s.get("/assets/sub/dir.css"), 404, "not_found");
            assertError(s.get("/assets/"), 404, "not_found");

            HttpResponse<String> favicon = s.get("/favicon.ico");
            Assert.eq(302, favicon.statusCode());
            Assert.eq("/assets/favicon.svg", favicon.headers().firstValue("Location").orElse(null));
        }
    }

    @Test
    public void missingDashboardAndDisabledDashboard() throws Exception {
        try (TestServer s = startDefault()) {
            assertError(s.get("/"), 404, "not_found");
        }
        assets.put("index.html", "<html></html>");
        try (TestServer s = start("dashboard = false", "[source:app]\npath = a.log\ninterval = 1h\n")) {
            assertError(s.get("/"), 404, "not_found");
            assertError(s.get("/index.html"), 404, "not_found");
        }
    }

    @Test
    public void unexpectedExceptionsBecome500AndTheServerKeepsWorking() throws Exception {
        Function<String, InputStream> exploding = name -> {
            throw new IllegalStateException("boom");
        };
        Temp.file(dir, "app.log", "x\n");
        Config config = ConfigParser.parse("[server]\nport = 0\n[log]\nlevel = error\n[source:app]\npath = app.log\n",
                dir.resolve("applogger.conf"));
        java.io.ByteArrayOutputStream logged = new java.io.ByteArrayOutputStream();
        com.yarlis.applogger.util.Log.setConsoleStream(new java.io.PrintStream(logged, true, StandardCharsets.UTF_8));
        try (App app = App.start(config, exploding)) {
            java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(
                    java.net.URI.create("http://127.0.0.1:" + app.port() + "/assets/app.css")).build();
            HttpResponse<String> r = client.send(req, HttpResponse.BodyHandlers.ofString());
            Assert.eq(500, r.statusCode());
            Assert.eq("internal_error", MiniJson.object(r.body()).get("error"));
            Assert.notContains(r.body(), "boom");
            java.net.http.HttpRequest health = java.net.http.HttpRequest.newBuilder(
                    java.net.URI.create("http://127.0.0.1:" + app.port() + "/api/v1/health")).build();
            Assert.eq(200, client.send(health, HttpResponse.BodyHandlers.ofString()).statusCode());
            if (client instanceof AutoCloseable c) {
                c.close();
            }
        } finally {
            com.yarlis.applogger.util.Log.setConsoleStream(null);
        }
        Assert.contains(logged.toString(StandardCharsets.UTF_8), "ERROR HTTP GET /assets/app.css failed");
    }

    @Test
    public void jsonEscapingOfLogContent() throws Exception {
        byte[] content = ("quote \" back \\ tab \t ctl \u0001 end\n").getBytes(StandardCharsets.UTF_8);
        byte[] bad = {'b', 'a', 'd', ' ', (byte) 0xC3, '\n'};
        byte[] all = new byte[content.length + bad.length];
        System.arraycopy(content, 0, all, 0, content.length);
        System.arraycopy(bad, 0, all, content.length, bad.length);
        Temp.file(dir, "weird.log", all);
        try (TestServer s = start("", "[source:weird]\npath = weird.log\ninterval = 1h\n")) {
            HttpResponse<String> r = s.get("/api/v1/sources/weird?refresh=true");
            Assert.contains(r.body(), "\\u0009");
            Assert.contains(r.body(), "\\u0001");
            Map<String, Object> snap = TestServer.json(r);
            Assert.eq(List.of("quote \" back \\ tab \t ctl \u0001 end", "bad �"), lines(snap, 0));
        }
    }

    @Test
    public void httpThreadsAreDaemonsWithClearNames() throws Exception {
        try (TestServer s = startDefault()) {
            for (int i = 0; i < 10; i++) {
                s.get("/api/v1/health");
            }
            List<Thread> threads = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.getName().startsWith("applogger-http-")).toList();
            Assert.isFalse(threads.isEmpty(), "worker threads exist");
            for (Thread t : threads) {
                Assert.isTrue(t.isDaemon(), t.getName() + " is a daemon");
            }
            Assert.isTrue(threads.size() <= WebServer.THREADS + 1, "at most 8 workers: " + threads.size());
            Thread dispatcher = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.getName().equals("HTTP-Dispatcher")).findFirst().orElse(null);
            if (dispatcher != null) {
                Assert.isTrue(dispatcher.isDaemon(), "JDK dispatcher thread is a daemon");
            }
        }
    }

    @Test
    public void bindGuard() throws Exception {
        WebServer.checkBindGuard(new com.yarlis.applogger.config.ServerConfig("0.0.0.0", 0, TOKEN, false, true, null),
                false);
        WebServer.checkBindGuard(new com.yarlis.applogger.config.ServerConfig("0.0.0.0", 0, null, true, true, null),
                false);
        WebServer.checkBindGuard(com.yarlis.applogger.config.ServerConfig.DEFAULT, true);
        IllegalStateException e = Assert.throwsType(IllegalStateException.class, () -> WebServer.checkBindGuard(
                new com.yarlis.applogger.config.ServerConfig("0.0.0.0", 0, null, false, true, null), false));
        Assert.contains(e.getMessage(), "without a token");
        Config config = ConfigParser.parse("[server]\nhost = 0.0.0.0\nport = 0\n[log]\nlevel = error\n"
                + "[source:a]\npath = a.log\n", dir.resolve("applogger.conf"));
        Assert.throwsType(IllegalStateException.class, () -> App.start(config));
    }

    @Test
    public void anonymousModeRefusesProxiedRequests() throws Exception {
        try (TestServer s = startDefault()) {
            for (String header : new String[] {"Forwarded: for=203.0.113.7", "X-Forwarded-For: 203.0.113.7",
                    "X-Forwarded-Host: logs.example.com", "X-Real-IP: 203.0.113.7", "x-forwarded-for: 1.2.3.4"}) {
                for (String path : new String[] {"/api/v1/sources", "/api/v1/health", "/"}) {
                    String r = s.raw("GET " + path + " HTTP/1.1", header);
                    Assert.eq(403, TestServer.status(r), header + " " + path);
                    Assert.contains(r, "\"error\":\"forbidden\"");
                    Assert.contains(r, "anonymous access is only for direct local clients; set [server] token to"
                            + " use App Logger behind a proxy");
                }
            }
            Assert.eq(200, TestServer.status(s.raw("GET /api/v1/sources HTTP/1.1")), "direct clients still work");
        }
    }

    @Test
    public void proxyHeadersAreIgnoredWithAToken() throws Exception {
        Temp.file(dir, "app.log", "x\n");
        try (TestServer s = start("token = " + TOKEN, "[source:app]\npath = app.log\ninterval = 1h\n")) {
            String r = s.raw("GET /api/v1/sources HTTP/1.1", "X-Forwarded-For: 203.0.113.7",
                    "Authorization: Bearer " + TOKEN);
            Assert.eq(200, TestServer.status(r));
        }
    }

    @Test
    public void disabledDashboardAlsoHidesAssets() throws Exception {
        assets.put("index.html", "<html>dash</html>");
        assets.put("app.css", "body{}");
        Temp.file(dir, "a.log", "x\n");
        try (TestServer s = start("dashboard = false", "[source:app]\npath = a.log\ninterval = 1h\n")) {
            for (String path : new String[] {"/", "/index.html", "/assets/index.html", "/assets/app.css",
                    "/assets/missing.js"}) {
                assertError(s.get(path), 404, "not_found");
            }
            Assert.eq(200, s.get("/api/v1/sources/app").statusCode(), "the API still works");
        }
    }

    @Test
    public void textOutputCannotCarryTerminalEscapes() throws Exception {
        String hostile = "red \u001b[31mALERT\u001b[0m bell\u0007 nul\u0000 del\u007f csi\u009b2J tab\tok";
        Temp.file(dir, "evil.log", "plain\n" + hostile + "\n");
        try (TestServer s = start("", "[source:evil]\npath = evil.log\ninterval = 1h\n")) {
            Map<String, Object> json = TestServer.json(s.get("/api/v1/sources/evil?refresh=true"));
            Assert.eq(hostile, lines(json, 0).get(1), "JSON keeps the original (escaped) text");
            String expected = "plain\nred \uFFFD[31mALERT\uFFFD[0m bell\uFFFD nul\uFFFD del\uFFFD csi\uFFFD2J tab\tok\n";
            Assert.eq(expected, s.get("/api/v1/sources/evil/text").body());
            Assert.eq(expected, s.get("/api/v1/sources/evil?format=text").body());
        }
    }

    @Test
    public void jdkServerLimitsAreConfigured() {
        WebServer.tuneJdkServer();
        Assert.eq(512, WebServer.MAX_CONNECTIONS);
        Assert.notNull(System.getProperty("sun.net.httpserver.idleInterval"), "idleInterval set");
        Assert.notNull(System.getProperty("jdk.httpserver.maxConnections"), "maxConnections set");
    }

    @Test
    public void queryParsing() throws Exception {
        Assert.eq(Map.of(), WebServer.parseQuery(null));
        Assert.eq(Map.of(), WebServer.parseQuery(""));
        Assert.eq(Map.of("a", "1", "b", "x y", "c", ""), WebServer.parseQuery("a=1&b=x+y&c&&"));
        Assert.eq(Map.of("q", "a&b=c"), WebServer.parseQuery("q=a%26b%3Dc"));
        Assert.throwsType(HttpError.class, () -> WebServer.parseQuery("a=1&a=2"));
        Assert.throwsType(HttpError.class, () -> WebServer.parseQuery("a=%G1"));
    }

    @Test
    public void hostHeaderParsing() {
        Assert.isTrue(Auth.isLoopbackHost("localhost"), "localhost");
        Assert.isTrue(Auth.isLoopbackHost(" Localhost:8765 "), "with port");
        Assert.isTrue(Auth.isLoopbackHost("[::1]:1"), "ipv6");
        Assert.isFalse(Auth.isLoopbackHost(null), "null");
        Assert.isFalse(Auth.isLoopbackHost(""), "empty");
        Assert.isFalse(Auth.isLoopbackHost("[::1"), "unclosed");
        Assert.isFalse(Auth.isLoopbackHost("[::1]x"), "junk after bracket");
        Assert.isFalse(Auth.isLoopbackHost("localhost:"), "empty port");
        Assert.isFalse(Auth.isLoopbackHost("127.0.0.2"), "other loopback address names are not accepted");
        // ... unless that address is the one the server was told to bind to
        Assert.isTrue(Auth.isLoopbackHost("127.0.0.2:8765", "127.0.0.2"), "the configured loopback address");
        Assert.isTrue(Auth.isLoopbackHost("127.0.0.1", "127.0.0.2"), "127.0.0.1 stays accepted");
        Assert.isFalse(Auth.isLoopbackHost("127.0.0.3", "127.0.0.2"), "a different loopback address");
        Assert.isFalse(Auth.isLoopbackHost("evil.com", "127.0.0.2"), "foreign names stay refused");
        Assert.isFalse(Auth.isLoopbackHost("127.0.0.2.evil.com", "127.0.0.2"), "suffix trick");
        Assert.isTrue(Auth.isLoopbackHost("[0:0:0:0:0:0:0:1]:80", "0:0:0:0:0:0:0:1"), "configured IPv6 literal");
        Assert.isFalse(Auth.isLoopbackHost("[::2]", "::1"), "another IPv6 address");
        Assert.isTrue(Auth.isLoopbackHost("devbox:8765", "DevBox"), "configured local name, case-insensitive");
        // the 403 message names exactly what is accepted
        Assert.eq("localhost, 127.0.0.1 or [::1]", Auth.loopbackHostsText(null));
        Assert.eq("localhost, 127.0.0.1 or [::1]", Auth.loopbackHostsText("127.0.0.1"));
        Assert.eq("localhost, 127.0.0.1 or [::1]", Auth.loopbackHostsText("LOCALHOST"));
        Assert.eq("localhost, 127.0.0.1 or [::1]", Auth.loopbackHostsText("[::1]"));
        Assert.eq("localhost, 127.0.0.1, [::1] or 127.0.0.2", Auth.loopbackHostsText("127.0.0.2"));
        Assert.eq("localhost, 127.0.0.1, [::1] or [0:0:0:0:0:0:0:1]", Auth.loopbackHostsText("0:0:0:0:0:0:0:1"));
    }
}
