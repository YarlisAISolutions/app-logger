/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.List;

/** Windows: a native service registered with the Service Control Manager (Java 22+). */
final class WindowsNativeServiceManager implements ServiceManager {

    private final ServiceContext ctx;

    WindowsNativeServiceManager(ServiceContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public String mechanism(ServiceSpec spec) {
        return "Windows service";
    }

    @Override
    public String definitionLocation(ServiceSpec spec) {
        return "Windows service " + ServiceNames.windowsService(spec.name()) + " (services.msc)";
    }

    @Override
    public String logHint(ServiceSpec spec) {
        return logHintFor(spec);
    }

    static String logHintFor(ServiceSpec spec) {
        return spec.logFile() == null ? "the App Logger log file"
                : "Get-Content -Wait -Tail 50 " + PowerShell.quote(Text.windowsPath(spec.logFile()));
    }

    @Override
    public String describe(ServiceSpec spec) {
        return WindowsServiceScript.render(spec);
    }

    // ------------------------------------------------------------------ operations

    @Override
    public void install(ServiceSpec spec) throws ServiceException {
        requireElevation(ctx, spec);
        ctx.require(ctx.nativeSupported, unsupportedMessage());
        String svc = ServiceNames.windowsService(spec.name());
        List<String> command = PowerShell.command(WindowsServiceScript.render(spec));
        ServiceContext.check(ctx.execPowerShell(WindowsServiceScript.render(spec)), "Installing Windows service " + svc,
                command, "Look for errors from service " + svc + " in Event Viewer (Windows Logs > System)"
                        + " and in the log: " + logHint(spec)
                        + "\nTo use Task Scheduler instead, run the install again with --mode task.");
    }

    @Override
    public boolean uninstall(ServiceSpec spec) throws ServiceException {
        if (status(spec).state() == ServiceStatus.State.NOT_INSTALLED) {
            return false;
        }
        requireElevation(ctx, spec);
        String svc = ServiceNames.windowsService(spec.name());
        String script = WindowsServiceScript.uninstall(svc);
        ServiceContext.check(ctx.execPowerShell(script), "Removing Windows service " + svc,
                PowerShell.command(script), "Remove it by hand from an elevated prompt: sc.exe delete " + svc);
        return true;
    }

    @Override
    public void start(ServiceSpec spec) throws ServiceException {
        control(spec, WindowsServiceScript.start(ServiceNames.windowsService(spec.name())), "Starting");
    }

    @Override
    public void stop(ServiceSpec spec) throws ServiceException {
        control(spec, WindowsServiceScript.stop(ServiceNames.windowsService(spec.name())), "Stopping");
    }

    @Override
    public void restart(ServiceSpec spec) throws ServiceException {
        control(spec, WindowsServiceScript.restart(ServiceNames.windowsService(spec.name())), "Restarting");
    }

    @Override
    public ServiceStatus status(ServiceSpec spec) {
        String svc = ServiceNames.windowsService(spec.name());
        CommandRunner.Result result = ctx.queryPowerShell(WindowsServiceScript.status(svc));
        if (!result.ok()) {
            return ServiceStatus.of(ServiceStatus.State.UNKNOWN,
                    "Get-Service failed (exit " + result.exitCode() + "): " + result.output().strip());
        }
        String state = result.output().strip();
        switch (state) {
            case "":
                return ServiceStatus.of(ServiceStatus.State.NOT_INSTALLED, "no Windows service " + svc);
            case "Running":
            case "StartPending":
                return ServiceStatus.of(ServiceStatus.State.RUNNING, "service " + svc + " " + state);
            case "Stopped":
            case "StopPending":
            case "Paused":
                return ServiceStatus.of(ServiceStatus.State.STOPPED, "service " + svc + " " + state);
            default:
                return ServiceStatus.of(ServiceStatus.State.UNKNOWN, "service " + svc + " " + state);
        }
    }

    // ------------------------------------------------------------------ helpers

    private void control(ServiceSpec spec, String script, String what) throws ServiceException {
        String svc = ServiceNames.windowsService(spec.name());
        if (status(spec).state() == ServiceStatus.State.NOT_INSTALLED) {
            throw new ServiceException("The App Logger service '" + spec.name() + "' (system scope) is not installed:"
                    + " there is no Windows service " + svc + "."
                    + "\nInstall it with: " + ctx.hint("install", spec) + " --config FILE");
        }
        requireElevation(ctx, spec);
        ServiceContext.check(ctx.execPowerShell(script), what + " Windows service " + svc, PowerShell.command(script),
                "Look for errors from service " + svc + " in Event Viewer (Windows Logs > System) and in the log: "
                        + logHint(spec));
    }

    static String unsupportedMessage() {
        return "A native Windows service needs App Logger on Java 22 or newer (this is Java "
                + Runtime.version().feature() + "). Use the release archive, which bundles a suitable runtime,"
                + " or install with --mode task to use Task Scheduler instead.";
    }

    static void requireElevation(ServiceContext ctx, ServiceSpec spec) throws ServiceException {
        if (spec.scope() != Scope.SYSTEM) {
            return;
        }
        ctx.require(ctx.isWindowsElevated(), "A system service needs administrator rights, and this terminal is not"
                + " elevated. Open an elevated terminal (right-click PowerShell or Terminal > Run as administrator)"
                + " and run:\n  " + windowsRerun(ctx) + "\nOr install it for your user only with --scope user.");
    }

    private static String windowsRerun(ServiceContext ctx) {
        StringBuilder sb = new StringBuilder();
        for (String part : ctx.launcher()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(Text.win(part, false));
        }
        for (String arg : ctx.invocation) {
            sb.append(' ').append(Text.win(arg, false));
        }
        return sb.toString();
    }
}
