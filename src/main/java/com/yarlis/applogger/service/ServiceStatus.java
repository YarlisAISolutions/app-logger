/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

/**
 * What a service manager knows about an installed service.
 *
 * @param state  coarse state
 * @param detail human-readable detail from the OS (may be empty, never null)
 */
public record ServiceStatus(State state, String detail) {

    /** Coarse service state. */
    public enum State { RUNNING, STOPPED, NOT_INSTALLED, UNKNOWN }

    public ServiceStatus {
        if (state == null) {
            state = State.UNKNOWN;
        }
        detail = detail == null ? "" : detail.trim();
    }

    public static ServiceStatus of(State state, String detail) {
        return new ServiceStatus(state, detail);
    }

    /** {@code running}, {@code stopped}, {@code not installed} or {@code unknown}. */
    public String label() {
        return state.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }
}
