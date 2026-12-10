/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger;

import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigParser;
import com.yarlis.applogger.config.LogConfig;
import com.yarlis.applogger.http.WebServer;
import com.yarlis.applogger.scan.Scanner;
import com.yarlis.applogger.util.Log;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Application lifecycle (SPEC §7): load configuration, start the scanner and the
 * HTTP server, stop both on {@link #close()}.
 */
public final class App implements AutoCloseable {

    private final Config config;
    private final Scanner scanner;
    private final WebServer server;
    private final CountDownLatch terminated = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();

    private App(Config config, Scanner scanner, WebServer server) {
        this.config = config;
        this.scanner = scanner;
        this.server = server;
    }

    /** Load config, start scanner and HTTP server. Returns once listening. */
    public static App start(Path configFile) throws Exception {
        return start(ConfigParser.load(configFile));
    }

    /** Start scanner and HTTP server for an already-loaded configuration. Returns once listening. */
    public static App start(Config config) throws Exception {
        return start(config, null);
    }

    /**
     * Like {@link #start(Config)} with an explicit dashboard-asset loader (tests).
     *
     * @param assets loads an asset by flat file name; {@code null} = the classpath
     */
    public static App start(Config config, Function<String, InputStream> assets) throws Exception {
        LogConfig log = config.log();
        Log.configure(log.level(), log.file(), log.maxSize(), log.keep());
        Scanner scanner = new Scanner(config.sources());
        WebServer server = new WebServer(config, scanner, assets);
        try {
            server.start();
        } catch (Exception | Error e) {
            server.close();
            scanner.close();
            throw e;
        }
        App app = new App(config, scanner, server);
        Log.info(Version.banner() + " listening on " + app.url());
        if (config.file() != null) {
            Log.info("config " + config.file() + ", " + config.sources().size() + " source(s)");
        }
        scanner.start();
        return app;
    }

    /** Actual bound port (useful when port = 0). */
    public int port() {
        return server.port();
    }

    /** {@code http://<host>:<port>} with IPv6 literals in brackets. */
    public String url() {
        String host = config.server().host();
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        return "http://" + host + ":" + port();
    }

    public Config config() {
        return config;
    }

    public Scanner scanner() {
        return scanner;
    }

    /** Blocks until {@link #close()} has been called. */
    public void awaitTermination() throws InterruptedException {
        terminated.await();
    }

    /** Stops HTTP and the scanner. Idempotent; returns within about two seconds. */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            server.close();
        } finally {
            try {
                scanner.close();
            } finally {
                terminated.countDown();
                Log.info(Version.NAME + " stopped");
            }
        }
    }
}
