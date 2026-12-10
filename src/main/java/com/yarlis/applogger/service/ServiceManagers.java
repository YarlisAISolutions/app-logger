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
                return ctx.nativeSupported ? new WindowsNativeServiceManager(ctx) : new WindowsTaskServiceManager(ctx);
        }
    }
}
