/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.nio.file.Path;
import java.util.List;

/** Windows: a Task Scheduler task that starts at logon (user) or at boot as SYSTEM. */
final class WindowsTaskServiceManager implements ServiceManager {

    private final ServiceContext ctx;

    WindowsTaskServiceManager(ServiceContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public String mechanism(ServiceSpec spec) {
        return spec.scope() == Scope.SYSTEM
                ? "Task Scheduler task (at boot, as SYSTEM)"
                : "Task Scheduler task (at logon)";
    }

    @Override
    public String definitionLocation(ServiceSpec spec) {
        return "Task Scheduler " + ServiceNames.task(spec.name());
    }

    @Override
    public String logHint(ServiceSpec spec) {
        return WindowsNativeServiceManager.logHintFor(spec);
    }

    @Override
    public String describe(ServiceSpec spec) throws ServiceException {
        return WindowsTaskXml.render(spec, spec.scope() == Scope.USER ? ctx.windowsUser() : null);
    }

    // ------------------------------------------------------------------ operations

    @Override
    public void install(ServiceSpec spec) throws ServiceException {
        WindowsNativeServiceManager.requireElevation(ctx, spec);
        String task = ServiceNames.task(spec.name());
        String xml = describe(spec);
        // Stop a running instance first: with MultipleInstancesPolicy=IgnoreNew the
        // new definition would otherwise not take effect until the next logon/boot.
        ctx.exec("schtasks", "/End", "/TN", task);
        // Random name (Files.createTempFile): a predictable name could be pre-created by another user.
        Path file = ctx.writeTempFile("applogger-task-", ".xml", WindowsTaskXml.encode(xml));
        try {
            List<String> create = List.of("schtasks", "/Create", "/TN", task, "/XML", file.toString(), "/F");
            ServiceContext.check(ctx.exec(create), "Registering scheduled task " + task, create,
                    "Check the definition with 'applogger service print" + scopeArgs(spec)
                            + "'. If access is denied, " + (spec.scope() == Scope.SYSTEM
                            ? "open an elevated terminal (Run as administrator)."
                            : "make sure no administrator-owned task folder \\AppLogger\\ blocks it."));
        } finally {
            ctx.deleteFile(file);
        }
        if (spec.startMode() == StartMode.ON_DEMAND) {
            return;   // registered without a trigger; 'service start' runs it
        }
        // Scheduled: outside its window the process exits at once with 0.
        List<String> run = List.of("schtasks", "/Run", "/TN", task);
        ServiceContext.check(ctx.exec(run), "Starting scheduled task " + task, run,
                "The task is registered and starts at the next " + (spec.scope() == Scope.SYSTEM ? "boot" : "logon")
                        + ". Check its 'Last Run Result' in Task Scheduler and the log: " + logHint(spec));
    }

    @Override
    public boolean uninstall(ServiceSpec spec) throws ServiceException {
        if (status(spec).state() == ServiceStatus.State.NOT_INSTALLED) {
            return false;
        }
        WindowsNativeServiceManager.requireElevation(ctx, spec);
        String task = ServiceNames.task(spec.name());
        ctx.exec("schtasks", "/End", "/TN", task);   // not running is fine
        List<String> delete = List.of("schtasks", "/Delete", "/TN", task, "/F");
        ServiceContext.check(ctx.exec(delete), "Deleting scheduled task " + task, delete,
                "Delete it in Task Scheduler (taskschd.msc) under " + ServiceNames.taskFolder() + ".");
        return true;
    }

    @Override
    public void start(ServiceSpec spec) throws ServiceException {
        requireInstalled(spec);
        WindowsNativeServiceManager.requireElevation(ctx, spec);
        List<String> run = List.of("schtasks", "/Run", "/TN", ServiceNames.task(spec.name()));
        ServiceContext.check(ctx.exec(run), "Starting scheduled task " + ServiceNames.task(spec.name()), run,
                "Check the task's 'Last Run Result' in Task Scheduler and the log: " + logHint(spec));
    }

    @Override
    public void stop(ServiceSpec spec) throws ServiceException {
        ServiceStatus status = requireInstalled(spec);
        WindowsNativeServiceManager.requireElevation(ctx, spec);
        if (status.state() != ServiceStatus.State.RUNNING) {
            return;   // schtasks /End fails for a task that is not running
        }
        List<String> end = List.of("schtasks", "/End", "/TN", ServiceNames.task(spec.name()));
        ServiceContext.check(ctx.exec(end), "Stopping scheduled task " + ServiceNames.task(spec.name()), end,
                "End the task in Task Scheduler (taskschd.msc).");
    }

    @Override
    public void restart(ServiceSpec spec) throws ServiceException {
        stop(spec);
        ctx.sleep(1000);
        start(spec);
    }

    @Override
    public ServiceStatus status(ServiceSpec spec) throws ServiceException {
        String script = PowerShell.PRELUDE + "(Get-ScheduledTask -TaskPath " + PowerShell.quote(ServiceNames.taskFolder())
                + " -TaskName " + PowerShell.quote(spec.name()) + " -ErrorAction SilentlyContinue).State\n";
        CommandRunner.Result result = ctx.queryPowerShell(script);
        if (!result.ok()) {
            return ServiceStatus.of(ServiceStatus.State.UNKNOWN,
                    "Get-ScheduledTask failed (exit " + result.exitCode() + "): " + result.output().strip());
        }
        String state = result.output().strip();
        switch (state) {
            case "":
                return ServiceStatus.of(ServiceStatus.State.NOT_INSTALLED,
                        "no scheduled task " + ServiceNames.task(spec.name()));
            case "Running":
                return ServiceStatus.of(ServiceStatus.State.RUNNING, "task state Running");
            case "Ready":
            case "Disabled":
            case "Queued":
                return ServiceStatus.of(ServiceStatus.State.STOPPED, "task state " + state);
            default:
                return ServiceStatus.of(ServiceStatus.State.UNKNOWN, "task state " + state);
        }
    }

    private ServiceStatus requireInstalled(ServiceSpec spec) throws ServiceException {
        ServiceStatus status = status(spec);
        if (status.state() == ServiceStatus.State.NOT_INSTALLED) {
            throw new ServiceException("The App Logger service '" + spec.name() + "' (" + spec.scope().id()
                    + " scope) is not installed: there is no scheduled task " + ServiceNames.task(spec.name()) + "."
                    + "\nInstall it with: " + ctx.hint("install", spec) + " --config FILE");
        }
        return status;
    }

    private static String scopeArgs(ServiceSpec spec) {
        return (spec.scope() == Scope.SYSTEM ? " --scope system" : "")
                + (ServiceNames.isDefault(spec.name()) ? "" : " --name " + spec.name()) + " --mode task";
    }
}
