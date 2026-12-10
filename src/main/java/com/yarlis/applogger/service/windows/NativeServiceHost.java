/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service.windows;

/**
 * Hosts App Logger as a real Windows service (visible in {@code services.msc}),
 * talking to the Service Control Manager directly from Java.
 *
 * <p>This is the <strong>baseline</strong> class for Java 17–21, where the Foreign
 * Function &amp; Memory API is not available: it always reports "not supported" and
 * callers fall back to Task Scheduler. On Java 22+ the multi-release JAR replaces
 * it with the implementation in {@code src/main/java22}.
 */
public final class NativeServiceHost {

    private NativeServiceHost() {
    }

    /** {@code true} only on Windows with Java 22 or newer. */
    public static boolean isSupported() {
        return false;
    }

    /**
     * Connects this process to the Service Control Manager, runs {@code body} and
     * blocks until the service has stopped.
     *
     * @return the process exit code
     */
    public static int run(String serviceName, ServiceBody body) {
        throw new UnsupportedOperationException(
                "Native Windows service hosting requires Java 22 or newer (running Java "
                        + Runtime.version().feature() + ")");
    }
}
