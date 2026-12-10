/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

import com.sun.net.httpserver.Headers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;

/**
 * Token authentication and the DNS-rebinding Host check (SPEC §6 Security).
 * Tokens are only accepted from headers, compared in constant time, and never logged.
 */
final class Auth {

    static final String TOKEN_HEADER = "X-AppLogger-Token";

    private final byte[] token;

    Auth(String token) {
        this.token = token == null ? null : token.getBytes(StandardCharsets.UTF_8);
    }

    boolean required() {
        return token != null;
    }

    /** True when no token is configured, or a header carries the right one. */
    boolean authorized(Headers headers) {
        if (token == null) {
            return true;
        }
        boolean ok = false;
        List<String> auth = headers.get("Authorization");
        if (auth != null) {
            for (String value : auth) {
                String v = value.trim();
                if (v.length() > 7 && v.substring(0, 7).equalsIgnoreCase("Bearer ")) {
                    ok |= matches(v.substring(7).trim());
                }
            }
        }
        List<String> custom = headers.get(TOKEN_HEADER);
        if (custom != null) {
            for (String value : custom) {
                ok |= matches(value.trim());
            }
        }
        return ok;
    }

    private boolean matches(String candidate) {
        return MessageDigest.isEqual(candidate.getBytes(StandardCharsets.UTF_8), token);
    }

    /**
     * True when the {@code Host} header names the loopback interface:
     * {@code localhost}, {@code 127.0.0.1} or {@code [::1]}, with or without a port.
     */
    static boolean isLoopbackHost(String hostHeader) {
        return isLoopbackHost(hostHeader, null);
    }

    /**
     * Like {@link #isLoopbackHost(String)}, and also accepts the configured bind host
     * itself. The bind guard treats every loopback address as local, so a server bound
     * to, say, {@code 127.0.0.2} must accept {@code Host: 127.0.0.2}; other names stay
     * refused, which keeps the DNS-rebinding defence intact.
     */
    static boolean isLoopbackHost(String hostHeader, String configuredHost) {
        if (hostHeader == null) {
            return false;
        }
        String configured = bare(configuredHost);
        boolean configuredIsIpv6 = configured.indexOf(':') >= 0;
        String host = hostHeader.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close < 0) {
                return false;
            }
            String rest = host.substring(close + 1);
            if (!rest.isEmpty() && !rest.matches(":\\d{1,5}")) {
                return false;
            }
            String inner = host.substring(1, close);
            return inner.equals("::1") || (configuredIsIpv6 && inner.equals(configured));
        }
        int colon = host.indexOf(':');
        String name = host;
        if (colon >= 0) {
            if (!host.substring(colon).matches(":\\d{1,5}")) {
                return false;
            }
            name = host.substring(0, colon);
        }
        return name.equals("localhost") || name.equals("127.0.0.1")
                || (!configured.isEmpty() && !configuredIsIpv6 && name.equals(configured));
    }

    /**
     * The Host values {@link #isLoopbackHost(String, String)} accepts, as text for the
     * 403 message: the three standard names, plus the configured bind host when it is
     * another one.
     */
    static String loopbackHostsText(String configuredHost) {
        String configured = bare(configuredHost);
        if (configured.isEmpty() || configured.equals("localhost") || configured.equals("127.0.0.1")
                || configured.equals("::1")) {
            return "localhost, 127.0.0.1 or [::1]";
        }
        return "localhost, 127.0.0.1, [::1] or " + (configured.indexOf(':') >= 0 ? "[" + configured + "]" : configured);
    }

    /** The configured host in lower case, without the brackets of an IPv6 literal. */
    private static String bare(String configuredHost) {
        String configured = configuredHost == null ? "" : configuredHost.trim().toLowerCase(Locale.ROOT);
        if (configured.startsWith("[") && configured.endsWith("]")) {
            configured = configured.substring(1, configured.length() - 1);
        }
        return configured;
    }
}
