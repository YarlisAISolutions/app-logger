/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

/**
 * The {@code [server]} section.
 *
 * @param host           bind address
 * @param port           TCP port, 0 = ephemeral
 * @param token          shared secret or {@code null} when not set
 * @param allowAnonymous allow a non-loopback bind without a token
 * @param dashboard      serve the web UI at {@code /}
 * @param corsOrigin     value for {@code Access-Control-Allow-Origin}, or {@code null}
 */
public record ServerConfig(String host, int port, String token, boolean allowAnonymous,
                           boolean dashboard, String corsOrigin) {

    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 8765;
    /** Minimum token length. */
    public static final int MIN_TOKEN_LENGTH = 8;
    /** Maximum token length. */
    public static final int MAX_TOKEN_LENGTH = 256;

    /**
     * Why {@code token} is unacceptable, or {@code null} when it is fine: 8-256 characters of
     * printable ASCII without spaces (0x21-0x7E), so it survives HTTP header encoding.
     */
    public static String tokenProblem(String token) {
        if (token.length() < MIN_TOKEN_LENGTH || token.length() > MAX_TOKEN_LENGTH) {
            return "must be " + MIN_TOKEN_LENGTH + " to " + MAX_TOKEN_LENGTH + " characters long";
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                return "may only contain printable ASCII characters without spaces";
            }
        }
        return null;
    }

    public static final ServerConfig DEFAULT =
            new ServerConfig(DEFAULT_HOST, DEFAULT_PORT, null, false, true, null);

    public ServerConfig {
        if (host == null || host.isBlank()) {
            host = DEFAULT_HOST;
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        if (token != null && token.isEmpty()) {
            token = null;
        }
        if (corsOrigin != null && corsOrigin.isEmpty()) {
            corsOrigin = null;
        }
    }

    /** True when a token is configured and API routes need it. */
    public boolean authRequired() {
        return token != null;
    }

    /** Hides the token so the record can be logged safely. */
    @Override
    public String toString() {
        return "ServerConfig[host=" + host + ", port=" + port + ", token=" + (token == null ? "unset" : "***")
                + ", allowAnonymous=" + allowAnonymous + ", dashboard=" + dashboard
                + ", corsOrigin=" + corsOrigin + "]";
    }
}
