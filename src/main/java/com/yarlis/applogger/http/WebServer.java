/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yarlis.applogger.Version;
import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ServerConfig;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.config.Values;
import com.yarlis.applogger.scan.Scanner;
import com.yarlis.applogger.scan.SourceSnapshot;
import com.yarlis.applogger.scan.Status;
import com.yarlis.applogger.util.ControlChars;
import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The HTTP API and dashboard server (SPEC §6): one root context, our own router,
 * a bounded pool of daemon worker threads.
 *
 * <p>The JDK server reads each request on a worker thread, so a client that sends
 * its request very slowly (or never finishes it) occupies a worker. Three measures
 * keep such clients from starving everyone else: the pool is much larger than the
 * handful of legitimate clients a log viewer has, the JDK's request/response
 * timers close connections that take too long ({@link #tuneJdkServer()}), and
 * the handler never waits for a request body — every route is a {@code GET} or
 * {@code HEAD}. (When an exchange is closed the JDK itself skips a small unread
 * body so the connection can be reused; that wait is covered by the same timer.)
 */
public final class WebServer implements AutoCloseable {

    /** Classpath folder of the dashboard assets. */
    public static final String ASSET_ROOT = "/com/yarlis/applogger/web/";
    /** Largest static asset served. */
    static final int MAX_ASSET_BYTES = 8 * 1024 * 1024;
    static final int THREADS = 32;
    static final int BACKLOG = 64;
    static final int MAX_QUERY_LENGTH = 200;
    /** Seconds a client gets to send a complete request before the connection is closed. */
    static final int REQUEST_TIMEOUT_SECONDS = 10;
    /** Seconds a client gets to read a response before the connection is closed. */
    static final int RESPONSE_TIMEOUT_SECONDS = 60;
    /** Upper bound on simultaneously open connections. */
    static final int MAX_CONNECTIONS = 512;
    /** Seconds an idle keep-alive connection is kept open. */
    static final int IDLE_INTERVAL_SECONDS = 10;
    /** Request headers that show a reverse proxy in front of the server. */
    static final List<String> PROXY_HEADERS = List.of("Forwarded", "X-Forwarded-For", "X-Forwarded-Host",
            "X-Real-IP");
    private static final Pattern ASSET_NAME = Pattern.compile("[A-Za-z0-9._-]+");
    private static final String API = "/api/v1/";
    private static final String CSP = "default-src 'self'; frame-ancestors 'none'";

    private final Config config;
    private final Scanner scanner;
    private final Function<String, InputStream> assets;
    private final Auth auth;
    private final Instant startedAt = Instant.now();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile HttpServer server;
    private volatile ExecutorService pool;
    private volatile boolean hostCheck;

    /**
     * @param config  configuration ({@code [server]} and the source list)
     * @param scanner snapshot source
     * @param assets  loads a dashboard asset by flat file name, returning {@code null} when it does not exist
     */
    public WebServer(Config config, Scanner scanner, Function<String, InputStream> assets) {
        this.config = config;
        this.scanner = scanner;
        this.assets = assets == null ? classpathAssets() : assets;
        this.auth = new Auth(config.server().token());
    }

    /** Assets from the classpath folder {@link #ASSET_ROOT}. */
    public static Function<String, InputStream> classpathAssets() {
        return name -> WebServer.class.getResourceAsStream(ASSET_ROOT + name);
    }

    /**
     * Applies the bind guard, binds and starts serving.
     *
     * @throws java.net.BindException when the port is in use
     * @throws IllegalStateException  when a non-loopback bind lacks a token and {@code allow-anonymous}
     */
    public void start() throws IOException {
        ServerConfig sc = config.server();
        InetAddress address = InetAddress.getByName(sc.host());
        boolean loopback = address.isLoopbackAddress();
        checkBindGuard(sc, loopback);
        hostCheck = loopback && !auth.required();

        tuneJdkServer();
        AtomicInteger counter = new AtomicInteger();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), runnable -> {
                    Thread thread = new Thread(runnable, "applogger-http-" + counter.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);   // idle workers go away; the pool only grows under load
        HttpServer http = HttpServer.create(new InetSocketAddress(address, sc.port()), BACKLOG);
        try {
            http.createContext("/", this::handle);
            http.setExecutor(executor);
            // The JDK's dispatcher thread inherits the daemon flag of the thread that calls start().
            Thread starter = new Thread(http::start, "applogger-http-start");
            starter.setDaemon(true);
            starter.start();
            starter.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            http.stop(0);
            executor.shutdownNow();
            throw new IOException("interrupted while starting the HTTP server", e);
        } catch (RuntimeException e) {
            http.stop(0);
            executor.shutdownNow();
            throw e;
        }
        server = http;
        pool = executor;
        if (!loopback && !auth.required()) {
            Log.warn("serving logs WITHOUT authentication on " + sc.host()
                    + " (allow-anonymous = true); anyone who can reach this port can read them");
        }
    }

    /**
     * Configures the JDK HTTP server's own limits. They are JVM-wide system properties
     * that the JDK reads once, when its server classes are first loaded, so this must
     * run before the first {@code HttpServer.create}. A value the operator set on the
     * command line ({@code -Dsun.net.httpserver.maxReqTime=…}) is left alone.
     */
    static void tuneJdkServer() {
        // Close a connection whose request (headers and body) is not complete in time.
        setIfAbsent("sun.net.httpserver.maxReqTime", Integer.toString(REQUEST_TIMEOUT_SECONDS));
        // Close a connection whose client does not read the response in time.
        setIfAbsent("sun.net.httpserver.maxRspTime", Integer.toString(RESPONSE_TIMEOUT_SECONDS));
        setIfAbsent("jdk.httpserver.maxConnections", Integer.toString(MAX_CONNECTIONS));
        // Close idle keep-alive connections after this many seconds.
        setIfAbsent("sun.net.httpserver.idleInterval", Integer.toString(IDLE_INTERVAL_SECONDS));
    }

    private static void setIfAbsent(String key, String value) {
        try {
            if (System.getProperty(key) == null) {
                System.setProperty(key, value);
            }
        } catch (SecurityException ignored) {
            // keep the JDK defaults
        }
    }

    /** The bind guard: a non-loopback address needs a token unless anonymous access is allowed explicitly. */
    static void checkBindGuard(ServerConfig sc, boolean loopback) {
        if (!loopback && sc.token() == null && !sc.allowAnonymous()) {
            throw new IllegalStateException("refusing to listen on " + sc.host()
                    + " without a token: set [server] token (8+ characters), bind to 127.0.0.1,"
                    + " or set allow-anonymous = true");
        }
    }

    /** The bound port. */
    public int port() {
        HttpServer s = server;
        return s == null ? -1 : s.getAddress().getPort();
    }

    /** Stops accepting connections and stops the worker threads. Idempotent. */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        HttpServer s = server;
        if (s != null) {
            s.stop(0);
        }
        ExecutorService p = pool;
        if (p != null) {
            p.shutdownNow();
            try {
                p.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ------------------------------------------------------------------ dispatch

    private void handle(HttpExchange exchange) {
        try {
            // The request body is deliberately not read here (see the class comment).
            boolean head = "HEAD".equalsIgnoreCase(exchange.getRequestMethod());
            Response response;
            try {
                response = route(exchange);
            } catch (HttpError e) {
                response = e.toResponse();
            } catch (Throwable t) {
                Log.error("HTTP " + exchange.getRequestMethod() + " " + safePath(exchange) + " failed", t);
                response = Response.error(500, "internal_error", "Internal server error");
            }
            send(exchange, response, head);
        } catch (IOException e) {
            Log.debug("HTTP client went away: " + Log.describe(e));
        } catch (Throwable t) {
            Log.error("HTTP response failed", t);
        } finally {
            exchange.close();
        }
    }

    private static String safePath(HttpExchange exchange) {
        URI uri = exchange.getRequestURI();
        String path = uri == null ? null : uri.getRawPath();
        return path == null ? "?" : path.length() > 200 ? path.substring(0, 200) + "..." : path;
    }

    private Response route(HttpExchange exchange) throws HttpError, IOException {
        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        URI uri = exchange.getRequestURI();
        String path = uri == null ? null : uri.getRawPath();
        if (path == null || !path.startsWith("/") || isUnsafe(path)) {
            throw HttpError.badRequest("Invalid path");
        }
        if (hostCheck && !Auth.isLoopbackHost(exchange.getRequestHeaders().getFirst("Host"),
                config.server().host())) {
            throw new HttpError(403, "forbidden",
                    "Host header must be " + Auth.loopbackHostsText(config.server().host()));
        }
        if (!auth.required()) {
            // Behind a proxy every client looks local: anonymous access would be open to whoever reaches the proxy.
            Headers headers = exchange.getRequestHeaders();
            for (String name : PROXY_HEADERS) {
                if (headers.containsKey(name)) {
                    throw new HttpError(403, "forbidden", "anonymous access is only for direct local clients;"
                            + " set [server] token to use App Logger behind a proxy");
                }
            }
        }
        boolean cors = config.server().corsOrigin() != null;
        if (cors && method.equals("OPTIONS")) {
            return Response.empty(204)
                    .header("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
                    .header("Access-Control-Allow-Headers", "Authorization, " + Auth.TOKEN_HEADER)
                    .header("Access-Control-Max-Age", "600");
        }
        if (!method.equals("GET") && !method.equals("HEAD")) {
            return Response.error(405, "method_not_allowed", "Method " + method + " is not allowed")
                    .header("Allow", allowed());
        }

        if (path.equals("/") || path.equals("/index.html")) {
            return dashboard();
        }
        if (path.equals("/favicon.ico")) {
            return Response.empty(302).header("Location", "/assets/favicon.svg");
        }
        if (path.startsWith("/assets/")) {
            return asset(path.substring("/assets/".length()));
        }
        if (path.equals(API + "health")) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("status", "UP");
            map.put("version", Version.get());
            return Response.json(200, map);
        }
        if (path.equals(API + "info")) {
            requireAuth(exchange.getRequestHeaders());
            return info();
        }
        if (path.equals(API + "sources")) {
            requireAuth(exchange.getRequestHeaders());
            List<Object> list = new ArrayList<>();
            for (SourceSnapshot s : scanner.snapshots()) {
                list.add(SourceViews.summary(s));
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("sources", list);
            return Response.json(200, map);
        }
        if (path.startsWith(API + "sources/")) {
            requireAuth(exchange.getRequestHeaders());
            String rest = path.substring((API + "sources/").length());
            boolean text = false;
            if (rest.endsWith("/text")) {
                rest = rest.substring(0, rest.length() - "/text".length());
                text = true;
            }
            if (!SourceConfig.NAME.matcher(rest).matches()) {
                throw HttpError.notFound("No such source");
            }
            return source(rest, text, uri.getRawQuery());
        }
        throw HttpError.notFound("Not found: " + (path.length() > 100 ? path.substring(0, 100) + "..." : path));
    }

    private String allowed() {
        return config.server().corsOrigin() != null ? "GET, HEAD, OPTIONS" : "GET, HEAD";
    }

    /** SPEC §6: reject {@code ..}, {@code \}, {@code %2e}, {@code %2f}, {@code %5c} and NUL. */
    static boolean isUnsafe(String rawPath) {
        String lower = rawPath.toLowerCase(Locale.ROOT);
        return lower.contains("..") || lower.indexOf('\\') >= 0 || lower.indexOf('\0') >= 0
                || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c") || lower.contains("%00");
    }

    private void requireAuth(Headers headers) throws HttpError {
        if (!auth.authorized(headers)) {
            throw new HttpError(401, "unauthorized", "A valid token is required (Authorization: Bearer <token>)");
        }
    }

    private Response dashboard() throws HttpError, IOException {
        if (!config.server().dashboard()) {
            throw HttpError.notFound("The dashboard is disabled");
        }
        byte[] html = load("index.html");
        if (html == null) {
            throw HttpError.notFound("Dashboard is not available in this build");
        }
        return new Response(200, ContentTypes.forName("index.html"), html)
                .header("Content-Security-Policy", CSP);
    }

    private Response asset(String name) throws HttpError, IOException {
        if (!config.server().dashboard()) {
            throw HttpError.notFound("The dashboard is disabled");
        }
        if (!ASSET_NAME.matcher(name).matches()) {
            throw HttpError.notFound("No such asset");
        }
        byte[] bytes = load(name);
        if (bytes == null) {
            throw HttpError.notFound("No such asset: " + (name.length() > 100 ? name.substring(0, 100) + "..." : name));
        }
        Response response = new Response(200, ContentTypes.forName(name), bytes);
        if (name.toLowerCase(Locale.ROOT).endsWith(".html")) {
            response.header("Content-Security-Policy", CSP);
        }
        return response;
    }

    private byte[] load(String name) throws IOException {
        try (InputStream in = assets.apply(name)) {
            if (in == null) {
                return null;
            }
            byte[] bytes = in.readNBytes(MAX_ASSET_BYTES + 1);
            if (bytes.length > MAX_ASSET_BYTES) {
                throw new IOException("asset too large: " + name);
            }
            return bytes;
        }
    }

    private Response info() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", Version.NAME);
        map.put("version", Version.get());
        map.put("startedAt", startedAt.toString());
        map.put("uptimeSeconds", Duration.between(startedAt, Instant.now()).getSeconds());
        map.put("java", System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")");
        map.put("os", Platform.describe());
        map.put("pid", ProcessHandle.current().pid());
        map.put("configFile", config.file() == null ? null : config.file().toString());
        map.put("sourceCount", config.sources().size());
        map.put("authRequired", auth.required());
        return Response.json(200, map);
    }

    private Response source(String name, boolean textRoute, String rawQuery) throws HttpError {
        Optional<SourceConfig> configured = config.source(name);
        if (configured.isEmpty()) {
            throw HttpError.notFound("No such source: " + name);
        }
        Map<String, String> query = parseQuery(rawQuery);
        Integer lines = null;
        if (query.containsKey("lines")) {
            try {
                lines = Values.parseInt(query.get("lines"), 1, configured.get().lines());
            } catch (IllegalArgumentException e) {
                throw HttpError.badRequest("lines: " + e.getMessage());
            }
        }
        String q = query.get("q");
        if (q != null && q.codePointCount(0, q.length()) > MAX_QUERY_LENGTH) {
            throw HttpError.badRequest("q: at most " + MAX_QUERY_LENGTH + " characters");
        }
        boolean refresh = false;
        if (query.containsKey("refresh")) {
            try {
                refresh = Values.parseBool(query.get("refresh"));
            } catch (IllegalArgumentException e) {
                throw HttpError.badRequest("refresh: " + e.getMessage());
            }
        }
        boolean text = textRoute;
        if (query.containsKey("format")) {
            String format = query.get("format").toLowerCase(Locale.ROOT);
            if (format.equals("text")) {
                text = true;
            } else if (!format.equals("json")) {
                throw HttpError.badRequest("format: must be 'json' or 'text'");
            }
        }

        SourceSnapshot snapshot = refresh ? scanner.refresh(name)
                : scanner.snapshot(name).orElseThrow(() -> HttpError.notFound("No such source: " + name));
        snapshot = SourceViews.filter(snapshot, q, lines);
        if (!text) {
            return Response.json(200, SourceViews.full(snapshot));
        }
        Status status = snapshot.status();
        switch (status) {
            case PENDING:
                return Response.text(503, "source '" + name + "' has not been scanned yet\n")
                        .header("Retry-After", "1");
            case MISSING:
                return Response.text(404, "source '" + name + "': no file matches "
                        + ControlChars.replace(snapshot.path()) + "\n");
            case ERROR:
                return Response.text(500, "source '" + name + "': " + oneLine(snapshot.error()) + "\n");
            default:
                return Response.text(200, SourceViews.text(snapshot));
        }
    }

    private static String oneLine(String text) {
        return text == null ? "error" : ControlChars.replace(text.replace('\r', ' ').replace('\n', ' '));
    }

    /** Parses {@code a=1&b=2}. Duplicate keys and malformed escapes are a 400. */
    static Map<String, String> parseQuery(String rawQuery) throws HttpError {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return map;
        }
        if (rawQuery.length() > 4096) {
            throw HttpError.badRequest("query string too long");
        }
        for (String part : rawQuery.split("&")) {
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            String key;
            String value;
            try {
                key = URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), StandardCharsets.UTF_8);
                value = eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw HttpError.badRequest("malformed query string");
            }
            if (map.put(key, value) != null) {
                throw HttpError.badRequest("parameter '" + key + "' given more than once");
            }
        }
        return map;
    }

    private void send(HttpExchange exchange, Response response, boolean head) throws IOException {
        Headers h = exchange.getResponseHeaders();
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Cache-Control", "no-store");
        h.set("Referrer-Policy", "no-referrer");
        String cors = config.server().corsOrigin();
        if (cors != null) {
            h.set("Access-Control-Allow-Origin", cors);
            h.set("Vary", "Origin");
        }
        if (response.contentType != null) {
            h.set("Content-Type", response.contentType);
        }
        for (Map.Entry<String, String> e : response.headers.entrySet()) {
            h.set(e.getKey(), e.getValue());
        }
        int status = response.status;
        byte[] body = response.body;
        boolean noBody = status == 204 || status == 304 || (status >= 100 && status < 200);
        if (head || noBody) {
            if (head && !noBody) {
                h.set("Content-Length", Integer.toString(body.length));
            }
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        if (body.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
