/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.qa;

import com.yarlis.applogger.cli.Main;
import com.yarlis.applogger.http.TestServer;
import com.yarlis.applogger.tail.TailOptions;
import com.yarlis.applogger.tail.TailReader;
import com.yarlis.applogger.tail.TailResult;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * QA regression tests for confirmed defects. Each test FAILS on the current code and
 * passes once the defect is fixed.
 */
public class QaDefectsTest {

    private static final String CONFIG = "[server]\nport = 0\n[source:app]\npath = app.log\n";

    /**
     * QA-01: eight clients that send an incomplete request header (and never finish it)
     * occupy all eight worker threads, so the server stops answering anyone (slowloris).
     */
    @Test(timeoutSeconds = 60)
    public void serverStaysResponsiveWhileEightClientsSendIncompleteHeaders() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "hello\n");
        try (TestServer server = TestServer.start(dir, CONFIG, null)) {
            List<Socket> slow = new ArrayList<>();
            try {
                for (int i = 0; i < 8; i++) {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress("127.0.0.1", server.app.port()), 5000);
                    s.getOutputStream().write(("GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                    slow.add(s);
                }
                Thread.sleep(300);
                Assert.eq(200, healthStatus(server.app.port(), 30_000),
                        "health must still answer while slow clients hold connections");
            } finally {
                for (Socket s : slow) {
                    s.close();
                }
            }
        }
    }

    /**
     * QA-02: a client that announces a request body and never sends it pins a worker in
     * {@code WebServer.drain}; eight such clients make the server unresponsive.
     */
    @Test(timeoutSeconds = 60)
    public void serverStaysResponsiveWhileClientsWithholdDeclaredBody() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "hello\n");
        try (TestServer server = TestServer.start(dir, CONFIG, null)) {
            List<Socket> slow = new ArrayList<>();
            try {
                for (int i = 0; i < 8; i++) {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress("127.0.0.1", server.app.port()), 5000);
                    s.getOutputStream().write(("GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n"
                            + "Content-Length: 100000\r\n\r\nabc").getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                    slow.add(s);
                }
                Thread.sleep(300);
                Assert.eq(200, healthStatus(server.app.port(), 30_000),
                        "health must still answer while clients withhold their bodies");
            } finally {
                for (Socket s : slow) {
                    s.close();
                }
            }
        }
    }

    /**
     * QA-03: binding to an address that is not on this machine fails with
     * "Cannot assign requested address", but {@code run} reports "the port is already in use".
     */
    @Test
    public void bindToForeignAddressIsNotReportedAsPortInUse() throws Exception {
        String foreign = "192.0.2.1";   // TEST-NET-1, never assigned to a host
        boolean bindable;
        try (ServerSocket probe = new ServerSocket()) {
            probe.bind(new InetSocketAddress(InetAddress.getByName(foreign), 0));
            bindable = true;
        } catch (IOException e) {
            bindable = false;
        }
        Assume.that(!bindable, foreign + " is bindable on this machine");
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "x\n");
        Path conf = Temp.file(dir, "applogger.conf",
                "[server]\nhost = " + foreign + "\nport = 0\ntoken = abcdefgh1234\n[source:app]\npath = app.log\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int rc = Main.execute(new String[] {"run", "--config", conf.toString()},
                new ByteArrayInputStream(new byte[0]), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        String text = err.toString(StandardCharsets.UTF_8);
        Assert.eq(1, rc, "exit code; stderr=" + text);
        Assert.notContains(text, "already in use");
        Assert.contains(text, foreign);
    }

    /** QA-04: a file that holds only a UTF-8 BOM is empty, but it is reported as one empty line. */
    @Test
    public void bomOnlyFileHasNoLines() throws Exception {
        Path dir = Temp.dir();
        Path file = Temp.file(dir, "bom.log", new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
        TailResult result = TailReader.read(file, TailOptions.of(10));
        Assert.eq(0, result.lines().size(), "line count (lines=" + result.lines().size() + " x '" + String.join("|", result.lines()) + "')");
    }

    /**
     * QA-05: the 404 for an unknown asset echoes the whole requested name back
     * (unbounded attacker-controlled text), unlike the generic 404 which shortens to 100.
     */
    @Test
    public void unknownAssetErrorDoesNotEchoUnboundedName() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "x\n");
        try (TestServer server = TestServer.start(dir, CONFIG, null)) {
            String name = "a".repeat(5000);
            String raw = server.raw("GET /assets/" + name + " HTTP/1.1", "Host: localhost");
            Assert.eq(404, TestServer.status(raw));
            Assert.notContains(raw, "a".repeat(300));
        }
    }

    /** Sends GET /api/v1/health on a fresh socket and returns the status, or -1 on timeout. */
    private static int healthStatus(int port, int timeoutMillis) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(timeoutMillis);
            OutputStream out = socket.getOutputStream();
            out.write("GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = socket.getInputStream();
            byte[] head = in.readNBytes(12);
            if (head.length < 12) {
                return -1;
            }
            return Integer.parseInt(new String(head, StandardCharsets.ISO_8859_1).substring(9, 12));
        } catch (SocketTimeoutException e) {
            return -1;
        }
    }
}
