/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.Locale;

/** Chooses the {@link ServiceManager} for the OS, scope and {@code --mode}. */
final class ServiceManagers {

    /** Windows mechanism selection ({@code --mode}). */
    enum Mode {
        AUTO, NATIVE, TASK;

        static Mode parse(String text) {
            if (text == null) {
                return null;
            }
            switch (text.trim().toLowerCase(Locale.ROOT)) {
                case "auto":
                    return AUTO;
                case "native":
                    return NATIVE;
                case "task":
                    return TASK;
                default:
                    return null;
            }
        }

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private ServiceManagers() {
    }

    /**
     * @param defining {@code true} for install/print (a definition is about to be
     *                 written); otherwise, in auto mode, an existing Windows service or
     *                 task is found by probing
     * @return the manager, or {@code null} when the OS has no supported mechanism
     */
    static ServiceManager select(ServiceContext ctx, Scope scope, Mode mode, boolean defining, ServiceSpec probe)
            throws ServiceException {
        switch (ctx.os) {
            case LINUX:
                return new SystemdServiceManager(ctx);
            case MACOS:
                return new LaunchdServiceManager(ctx);
            case WINDOWS:
                return selectWindows(ctx, scope, mode == null ? Mode.AUTO : mode, defining, probe);
            default:
                return null;
        }
    }

    private static ServiceManager selectWindows(ServiceContext ctx, Scope scope, Mode mode, boolean defining,
                                                ServiceSpec probe) throws ServiceException {
        switch (mode) {
            case NATIVE:
                if (scope != Scope.SYSTEM) {
                    throw ServiceException.usage("--mode native needs --scope system: a Windows service always runs"
                            + " for the whole machine. For your user only, use --mode task (the default for --scope user).");
                }
                if (defining && scheduled(probe)) {
                    throw ServiceException.usage("--start scheduled cannot be combined with --mode native: the"
                            + " Windows Service Control Manager has no schedule. Leave --mode out (or use --mode task)"
                            + " and the service is installed as a Task Scheduler task.");
                }
                if (defining && !ctx.nativeSupported) {
                    throw new ServiceException(WindowsNativeServiceManager.unsupportedMessage());
                }
                return new WindowsNativeServiceManager(ctx);
            case TASK:
                return new WindowsTaskServiceManager(ctx);
            case AUTO:
            default:
                if (scope == Scope.USER) {
                    return new WindowsTaskServiceManager(ctx);
                }
                if (!defining && probe != null) {
                    // Manage whatever was installed, whichever way that was.
                    WindowsNativeServiceManager nativeManager = new WindowsNativeServiceManager(ctx);
                    if (nativeManager.status(probe).state() != ServiceStatus.State.NOT_INSTALLED) {
                        return nativeManager;
                    }
                    WindowsTaskServiceManager taskManager = new WindowsTaskServiceManager(ctx);
                    if (taskManager.status(probe).state() != ServiceStatus.State.NOT_INSTALLED) {
                        return taskManager;
                    }
                }
                if (defining && scheduled(probe)) {
                    return new WindowsTaskServiceManager(ctx);   // the SCM has no schedule
                }
                return ctx.nativeSupported ? new WindowsNativeServiceManager(ctx) : new WindowsTaskServiceManager(ctx);
        }
    }

    private static boolean scheduled(ServiceSpec spec) {
        return spec != null && spec.startMode() == StartMode.SCHEDULED;
    }

    /**
     * Windows system scope has two mechanisms. The one {@code chosen} for a new
     * definition replaces an installation made with the other, so that a service is
     * never registered twice (which would start it twice, on the same port).
     *
     * @return the other mechanism when it holds an installation, otherwise {@code null}
     */
    static ServiceManager supersededWindows(ServiceContext ctx, ServiceManager chosen, ServiceSpec spec)
            throws ServiceException {
        if (ctx.os != com.yarlis.applogger.util.Platform.OS.WINDOWS || spec.scope() != Scope.SYSTEM
                || !ctx.isWindowsElevated()) {
            return null;   // without elevation the install stops before anything is replaced
        }
        ServiceManager other = chosen instanceof WindowsNativeServiceManager
                ? new WindowsTaskServiceManager(ctx) : new WindowsNativeServiceManager(ctx);
        // Only a definition that is known to exist is replaced: UNKNOWN means the query
        // failed, and removing on a guess would fail the install for the wrong reason.
        ServiceStatus.State state = other.status(spec).state();
        return state == ServiceStatus.State.RUNNING || state == ServiceStatus.State.STOPPED ? other : null;
    }
}
