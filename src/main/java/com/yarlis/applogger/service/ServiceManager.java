/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.List;

/**
 * One OS mechanism for running App Logger in the background (systemd, launchd,
 * Windows service, Task Scheduler). Implementations never print: they return data
 * or throw a {@link ServiceException} with a complete, user-facing message.
 */
public interface ServiceManager {

    /** Human name of the mechanism, e.g. {@code systemd user unit}. */
    String mechanism(ServiceSpec spec);

    /** Where the definition lives (file path, service name or task name). */
    String definitionLocation(ServiceSpec spec);

    /** How the user reads the service's log on this OS. */
    String logHint(ServiceSpec spec);

    /** The definition text that {@link #install} writes or registers. */
    String describe(ServiceSpec spec) throws ServiceException;

    /** Writes/replaces the definition, enables start at boot or login, and starts it now. */
    void install(ServiceSpec spec) throws ServiceException;

    /**
     * Stops the service and removes its definition.
     *
     * @return {@code false} when it was not installed (nothing done)
     */
    boolean uninstall(ServiceSpec spec) throws ServiceException;

    void start(ServiceSpec spec) throws ServiceException;

    void stop(ServiceSpec spec) throws ServiceException;

    void restart(ServiceSpec spec) throws ServiceException;

    ServiceStatus status(ServiceSpec spec) throws ServiceException;

    /** Extra advice printed after a successful install. */
    default List<String> postInstallNotes(ServiceSpec spec) {
        return List.of();
    }
}
