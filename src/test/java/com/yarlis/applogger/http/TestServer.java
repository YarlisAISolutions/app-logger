/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

import com.yarlis.applogger.App;
import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * Test fixture: an {@link App} on an ephemeral loopback port plus an HTTP client.
 * Closing it stops both, so no threads outlive a test.
 */
public final class TestServer implements AutoCloseable {

    public final App app;
    public final String base;
    private final ExecutorService executor;
    private final HttpClient client;

    private TestServer(App app) {
        this.app = app;
        this.base = "http://127.0.0.1:" + app.port();
        this.executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-http-client");
            t.setDaemon(true);
            return t;
        });
        this.client = HttpClient.newBuilder().executor(executor).connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** Parses {@code configText} as if it lived in {@code dir}/applogger.conf and starts it. */
    public static TestServer start(Path dir, String configText, Function<String, InputStream> assets)
            throws Exception {
        Config config = ConfigParser.parse(configText, dir.resolve("applogger.conf"), System::getenv,
                System::getProperty, dir);
        return new TestServer(App.start(config, assets));
    }

    public HttpResponse<String> get(String path, String... headers) throws Exception {
        return send("GET", path, headers);
    }

    public HttpResponse<String> send(String method, String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (headers.length > 0) {
            b.headers(headers);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public static Map<String, Object> json(HttpResponse<String> response) {
        return MiniJson.object(response.body());
    }

    /**
     * Sends a hand-written HTTP/1.1 request over a plain socket (for Host headers and
     * raw paths that a client library would refuse or normalise) and returns the whole response.
     */
    public String raw(String requestLine, String... headerLines) throws IOException {
        StringBuilder req = new StringBuilder(requestLine).append("\r\n");
        boolean hasHost = false;
        for (String h : headerLines) {
            hasHost |= h.toLowerCase(java.util.Locale.ROOT).startsWith("host:");
            req.append(h).append("\r\n");
        }
        if (!hasHost) {
            req.append("Host: 127.0.0.1:").append(app.port()).append("\r\n");
        }
        req.append("Connection: close\r\n\r\n");
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", app.port()), 5000);
            socket.setSoTimeout(10_000);
            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            in.transferTo(bytes);
            return bytes.toString(StandardCharsets.UTF_8);
        }
    }

    /** Status code of a raw response. */
    public static int status(String rawResponse) {
        return Integer.parseInt(rawResponse.substring(9, 12));
    }

    @Override
    public void close() {
        app.close();
        if (client instanceof AutoCloseable closeable) {   // Java 21+: release the client's threads now
            try {
                closeable.close();
            } catch (Exception ignored) {
                // best effort
            }
        }
        executor.shutdownNow();
    }
}
