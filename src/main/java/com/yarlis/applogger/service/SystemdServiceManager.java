/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.Log;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Linux: a systemd system unit or user unit. */
final class SystemdServiceManager implements ServiceManager {

    private final ServiceContext ctx;

    SystemdServiceManager(ServiceContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public String mechanism(ServiceSpec spec) {
        return spec.scope() == Scope.SYSTEM ? "systemd system unit" : "systemd user unit";
    }

    /** {@code /etc/systemd/system/<unit>} or {@code ${XDG_CONFIG_HOME:-~/.config}/systemd/user/<unit>}. */
    Path unitFile(ServiceSpec spec) {
        String unit = ServiceNames.systemdUnit(spec.name());
        if (spec.scope() == Scope.SYSTEM) {
            return Path.of("/etc/systemd/system").resolve(unit);
        }
        Path config = ctx.home.resolve(".config");
        String xdg = ctx.env("XDG_CONFIG_HOME");
        if (xdg != null) {
            try {
                Path candidate = Path.of(xdg.trim());
                if (candidate.isAbsolute()) {
                    config = candidate;
                }
            } catch (RuntimeException ignored) {
                // keep the default
            }
        }
        return config.resolve("systemd").resolve("user").resolve(unit);
    }

    @Override
    public String definitionLocation(ServiceSpec spec) {
        return unitFile(spec).toString();
    }

    @Override
    public String logHint(ServiceSpec spec) {
        String unit = ServiceNames.systemdUnit(spec.name());
        return spec.scope() == Scope.SYSTEM
                ? "journalctl -u " + unit + " -f"
                : "journalctl --user-unit " + unit + " -f";
    }

    @Override
    public String describe(ServiceSpec spec) {
        return SystemdUnit.render(spec);
    }

    @Override
    public List<String> postInstallNotes(ServiceSpec spec) {
        if (spec.scope() != Scope.USER) {
            return List.of();
        }
        String user = ctx.userName == null || ctx.userName.isBlank() ? "$USER" : ctx.userName;
        return List.of("A user service runs only while you are logged in. To keep it running after logout"
                + " and start it at boot, run once: sudo loginctl enable-linger " + Text.sh(user));
    }

    // ------------------------------------------------------------------ operations

    @Override
    public void install(ServiceSpec spec) throws ServiceException {
        requireSystemd();
        requirePrivileges(spec);
        Path unit = unitFile(spec);
        boolean existed = ctx.isRegularFile(unit);
        ctx.writeFile(unit, SystemdUnit.render(spec).getBytes(StandardCharsets.UTF_8), true);
        String name = ServiceNames.systemdUnit(spec.name());
        run(spec, "Reloading systemd", "daemon-reload");
        run(spec, "Enabling and starting " + name, "enable", "--now", name);
        if (existed) {
            // enable --now does not restart a running service: apply the new definition.
            run(spec, "Restarting " + name + " with the new definition", "restart", name);
        }
    }

    @Override
    public boolean uninstall(ServiceSpec spec) throws ServiceException {
        requireSystemd();
        Path unit = unitFile(spec);
        if (!ctx.isRegularFile(unit)) {
            return false;
        }
        requirePrivileges(spec);
        String name = ServiceNames.systemdUnit(spec.name());
        List<String> disable = systemctl(spec, "disable", "--now", name);
        CommandRunner.Result result = ctx.exec(disable);
        if (!result.ok()) {
            Log.warn("'" + ServiceContext.display(disable) + "' failed, removing the unit anyway: "
                    + result.output().strip());
        }
        ctx.deleteFile(unit);
        run(spec, "Reloading systemd", "daemon-reload");
        ctx.exec(systemctl(spec, "reset-failed", name));   // forget a failed state; may legitimately fail
        return true;
    }

    @Override
    public void start(ServiceSpec spec) throws ServiceException {
        simple(spec, "start", "Starting");
    }

    @Override
    public void stop(ServiceSpec spec) throws ServiceException {
        simple(spec, "stop", "Stopping");
    }

    @Override
    public void restart(ServiceSpec spec) throws ServiceException {
        simple(spec, "restart", "Restarting");
    }

    @Override
    public ServiceStatus status(ServiceSpec spec) throws ServiceException {
        if (!ctx.isRegularFile(unitFile(spec))) {
            return ServiceStatus.of(ServiceStatus.State.NOT_INSTALLED, "no unit file at " + unitFile(spec));
        }
        requireSystemd();
        String name = ServiceNames.systemdUnit(spec.name());
        CommandRunner.Result active = ctx.query(systemctl(spec, "is-active", name));
        CommandRunner.Result enabled = ctx.query(systemctl(spec, "is-enabled", name));
        String state = firstLine(active.output());
        String detail = state + (enabled.output().isBlank() ? "" : ", " + firstLine(enabled.output()));
        switch (state) {
            case "active":
            case "reloading":
            case "activating":
                return ServiceStatus.of(ServiceStatus.State.RUNNING, detail);
            case "inactive":
            case "failed":
            case "deactivating":
                return ServiceStatus.of(ServiceStatus.State.STOPPED, detail);
            default:
                return ServiceStatus.of(ServiceStatus.State.UNKNOWN,
                        "systemctl is-active printed '" + active.output().strip() + "'");
        }
    }

    // ------------------------------------------------------------------ helpers

    private void simple(ServiceSpec spec, String verb, String what) throws ServiceException {
        requireSystemd();
        String name = ServiceNames.systemdUnit(spec.name());
        if (!ctx.isRegularFile(unitFile(spec))) {
            throw notInstalled(spec);
        }
        requirePrivileges(spec);
        run(spec, what + " " + name, verb, name);
    }

    ServiceException notInstalled(ServiceSpec spec) {
        return new ServiceException("The App Logger service '" + spec.name() + "' (" + spec.scope().id()
                + " scope) is not installed: " + unitFile(spec) + " does not exist."
                + "\nInstall it with: " + ctx.hint("install", spec) + " --config FILE");
    }

    private void run(ServiceSpec spec, String what, String... args) throws ServiceException {
        List<String> command = systemctl(spec, args);
        CommandRunner.Result result = ctx.exec(command);
        ServiceContext.check(result, what, command, nextStep(spec, result));
    }

    private String nextStep(ServiceSpec spec, CommandRunner.Result result) {
        String output = result.output();
        if (spec.scope() == Scope.USER && (output.contains("bus") || output.contains("XDG_RUNTIME_DIR"))) {
            return "systemctl cannot reach your user service manager. Log in directly (not via 'su'/'sudo'),"
                    + " or run: sudo loginctl enable-linger \"$USER\" && export XDG_RUNTIME_DIR=/run/user/$(id -u)"
                    + " - then try again.";
        }
        return "See the details with: " + (spec.scope() == Scope.SYSTEM ? "systemctl status " : "systemctl --user status ")
                + ServiceNames.systemdUnit(spec.name()) + " and " + logHint(spec).replace(" -f", " -n 50")
                + ". Fix the problem, then run the command again.";
    }

    List<String> systemctl(ServiceSpec spec, String... args) {
        List<String> command = new ArrayList<>();
        command.add("systemctl");
        if (spec.scope() == Scope.USER) {
            command.add("--user");
        }
        command.addAll(List.of(args));
        return command;
    }

    private void requireSystemd() throws ServiceException {
        ctx.require(ctx.systemdPresent(), noSystemdMessage(ctx));
    }

    static String noSystemdMessage(ServiceContext ctx) {
        return "systemd is not running on this machine (no /run/systemd/system, or systemctl is not on the PATH),"
                + " so App Logger cannot install itself as a service here."
                + "\nShow the unit file to adapt it for your init system: applogger service print"
                + "\nOr run it in the background yourself:"
                + "\n  nohup applogger run --config /path/to/applogger.conf --log-file ~/applogger.log >/dev/null 2>&1 &";
    }

    private void requirePrivileges(ServiceSpec spec) throws ServiceException {
        if (spec.scope() != Scope.SYSTEM) {
            return;
        }
        ctx.require(ctx.isRoot(), "A system service needs root privileges. Run:\n  " + ctx.rerun(true)
                + "\nOr install it for your user only with --scope user.");
    }

    private static String firstLine(String text) {
        String stripped = text.strip();
        int nl = stripped.indexOf('\n');
        return (nl < 0 ? stripped : stripped.substring(0, nl)).strip();
    }
}
