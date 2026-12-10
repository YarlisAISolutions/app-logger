/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger;

import com.yarlis.applogger.config.ConfigException;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.InputStream;
import java.net.BindException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class AppTest {

    private final Path dir = Temp.dir();

    private Path config(String server) {
        Temp.file(dir, "app.log", "hello\n");
        return Temp.file(dir, "applogger.conf", "[server]\nport = 0\n" + server + "\n[log]\nlevel = warn\n"
                + "[source:app]\npath = app.log\ninterval = 200ms\n");
    }

    private static String get(int port, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        try (InputStream in = c.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    private static boolean appThreadsAlive() {
        return Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.isAlive()
                && (t.getName().startsWith("applogger-scan-") || t.getName().startsWith("applogger-http-")));
    }

    private static void awaitNoAppThreads() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (appThreadsAlive() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        Assert.isFalse(appThreadsAlive(), "no applogger threads left");
    }

    @Test
    public void startsFromAFileAndServes() throws Exception {
        try (App app = App.start(config(""))) {
            Assert.isTrue(app.port() > 0, "ephemeral port bound: " + app.port());
            Assert.eq("http://127.0.0.1:" + app.port(), app.url());
            Assert.contains(get(app.port(), "/api/v1/health"), "\"status\":\"UP\"");
            Assert.eq(dir.resolve("applogger.conf"), app.config().file());
        }
    }

    @Test
    public void closeIsIdempotentQuickAndReleasesThePort() throws Exception {
        App app = App.start(config(""));
        int port = app.port();
        get(port, "/api/v1/sources/app?refresh=true");
        long t0 = System.nanoTime();
        app.close();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Assert.isTrue(ms < 2500, "close took " + ms + " ms");
        app.close();
        app.close();
        try (ServerSocket again = new ServerSocket(port, 50, InetAddress.getLoopbackAddress())) {
            Assert.eq(port, again.getLocalPort());
        }
        awaitNoAppThreads();
    }

    @Test
    public void awaitTerminationReturnsAfterClose() throws Exception {
        App app = App.start(config(""));
        CountDownLatch returned = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            try {
                app.awaitTermination();
                returned.countDown();
            } catch (InterruptedException ignored) {
                // test ends
            }
        }, "test-waiter");
        waiter.setDaemon(true);
        waiter.start();
        Assert.isFalse(returned.await(300, TimeUnit.MILLISECONDS), "still running");
        app.close();
        Assert.isTrue(returned.await(3, TimeUnit.SECONDS), "awaitTermination returned");
        app.awaitTermination();   // returns immediately once closed
    }

    @Test
    public void portInUseFailsWithBindExceptionAndLeavesNothingRunning() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Path conf = config("");
            String text = java.nio.file.Files.readString(conf).replace("port = 0", "port = " + taken.getLocalPort());
            java.nio.file.Files.writeString(conf, text);
            Assert.throwsType(BindException.class, () -> App.start(conf));
        }
        awaitNoAppThreads();
    }

    @Test
    public void invalidConfigFails() {
        Path conf = Temp.file(dir, "bad.conf", "[server]\nport = nope\n");
        ConfigException e = Assert.throwsType(ConfigException.class, () -> App.start(conf));
        Assert.contains(e.getMessage(), "bad.conf:2: port:");
    }

    @Test
    public void ipv6UrlIsBracketed() throws Exception {
        Temp.file(dir, "app.log", "x\n");
        Path conf = Temp.file(dir, "v6.conf", "[server]\nhost = ::1\nport = 0\n[log]\nlevel = error\n"
                + "[source:app]\npath = app.log\n");
        App app;
        try {
            app = App.start(conf);
        } catch (java.net.SocketException e) {
            com.yarlis.applogger.testkit.Assume.skip("IPv6 loopback not available: " + e);
            return;
        }
        try (App running = app) {
            Assert.eq("http://[::1]:" + running.port(), running.url());
        }
    }
}
