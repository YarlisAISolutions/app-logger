/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service.windows;

/**
 * The work a native Windows service performs: start the application and return a
 * handle that stops it. Called once, on a thread owned by the Service Control Manager.
 */
@FunctionalInterface
public interface ServiceBody {

    /**
     * Starts the application and returns without blocking.
     *
     * @return a handle whose {@code close()} stops the application
     * @throws Exception if startup fails; the service then reports a failed start
     */
    AutoCloseable start() throws Exception;
}
