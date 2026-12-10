/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Slow and stalled clients must not be able to take the server away from everyone
 * else (the JDK server reads requests on worker threads, see {@link WebServer}).
 */
public class SlowClientTest {

    private static final String CONFIG = "[server]\nport = 0\n[source:app]\npath = app.log\n";
    private static final byte[] HALF_REQUEST =
            "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n".getBytes(StandardCharsets.ISO_8859_1);

    private static Socket stalled(int port) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
        socket.getOutputStream().write(HALF_REQUEST);
        socket.getOutputStream().flush();
        return socket;
    }

    /** A request that never completes is closed by the server after the request timeout. */
    @Test(timeoutSeconds = 90)
    public void stalledRequestIsClosedByTheServer() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "hello\n");
        try (TestServer server = TestServer.start(dir, CONFIG, null);
             Socket socket = stalled(server.app.port())) {
            socket.setSoTimeout((WebServer.REQUEST_TIMEOUT_SECONDS + 20) * 1000);
            long started = System.nanoTime();
            boolean closed;
            try (InputStream in = socket.getInputStream()) {
                closed = in.read() < 0;   // end of stream: the server hung up
            } catch (SocketTimeoutException e) {
                closed = false;
            } catch (IOException e) {
                closed = true;            // connection reset counts as closed
            }
            long millis = (System.nanoTime() - started) / 1_000_000L;
            long seconds = millis / 1000;
            Assert.isTrue(closed, "the server must drop a request that is still incomplete after "
                    + WebServer.REQUEST_TIMEOUT_SECONDS + " s (waited " + seconds + " s)");
            // The JDK documents maxReqTime in milliseconds but implements seconds: a value read as
            // milliseconds would hang up at once. Pin the unit on every JDK we run on.
            Assert.isTrue(millis >= 3000, "the server hung up after only " + millis
                    + " ms; sun.net.httpserver.maxReqTime must be interpreted as seconds");
        }
    }

    /** More stalled clients than worker threads: the server must recover by itself. */
    @Test(timeoutSeconds = 120)
    public void recoversWhenStalledClientsOutnumberWorkers() throws Exception {
        Path dir = Temp.dir();
        Temp.file(dir, "app.log", "hello\n");
        try (TestServer server = TestServer.start(dir, CONFIG, null)) {
            List<Socket> sockets = new ArrayList<>();
            try {
                for (int i = 0; i < WebServer.THREADS + 8; i++) {
                    sockets.add(stalled(server.app.port()));
                }
                // Every worker is now busy with a stalled client. Once the request timeout
                // has cleared them, a normal request must be answered.
                long deadline = System.nanoTime() + (WebServer.REQUEST_TIMEOUT_SECONDS + 30) * 1_000_000_000L;
                int status = -1;
                while (System.nanoTime() < deadline) {
                    try {
                        status = server.get("/api/v1/health").statusCode();
                        if (status == 200) {
                            break;
                        }
                    } catch (Exception retry) {
                        // not answering yet
                    }
                    Thread.sleep(250);
                }
                Assert.eq(200, status, "health after the stalled clients timed out");
            } finally {
                for (Socket socket : sockets) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                        // already closed by the server
                    }
                }
            }
        }
    }
}
