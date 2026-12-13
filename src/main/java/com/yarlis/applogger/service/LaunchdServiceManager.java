/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** macOS: a launchd LaunchAgent (user) or LaunchDaemon (system). */
final class LaunchdServiceManager implements ServiceManager {

    private static final Pattern STATE = Pattern.compile("(?m)^\\s*state = (\\S+)");
    private static final Pattern PID = Pattern.compile("(?m)^\\s*pid = (\\d+)");

    private final ServiceContext ctx;

    LaunchdServiceManager(ServiceContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public String mechanism(ServiceSpec spec) {
        return spec.scope() == Scope.SYSTEM ? "launchd daemon" : "launchd agent";
    }

    Path plistFile(ServiceSpec spec) {
        String file = ServiceNames.launchdLabel(spec.name()) + ".plist";
        return spec.scope() == Scope.SYSTEM
                ? Path.of("/Library/LaunchDaemons").resolve(file)
                : ctx.home.resolve("Library").resolve("LaunchAgents").resolve(file);
    }

    @Override
    public String definitionLocation(ServiceSpec spec) {
        return plistFile(spec).toString();
    }

    @Override
    public String logHint(ServiceSpec spec) {
        return spec.logFile() == null ? "Console.app" : "tail -f " + Text.sh(Text.unixPath(spec.logFile()));
    }

    @Override
    public String describe(ServiceSpec spec) {
        return LaunchdPlist.render(spec);
    }

    /** Domains to try, in order: {@code system}, or {@code gui/<uid>} then {@code user/<uid>}. */
    List<String> domains(ServiceSpec spec) throws ServiceException {
        if (spec.scope() == Scope.SYSTEM) {
            return List.of("system");
        }
        String uid = ctx.uid();
        // gui/<uid> exists only with a logged-in GUI session; over SSH or headless the
        // per-user background domain user/<uid> is the one that works.
        return List.of("gui/" + uid, "user/" + uid);
    }

    // ------------------------------------------------------------------ operations

    @Override
    public void install(ServiceSpec spec) throws ServiceException {
        requirePrivileges(spec);
        String label = ServiceNames.launchdLabel(spec.name());
        Path plist = plistFile(spec);
        if (spec.logFile() != null && spec.logFile().getParent() != null) {
            ctx.createDirectories(spec.logFile().getParent());
        }
        ctx.writeFile(plist, LaunchdPlist.render(spec).getBytes(StandardCharsets.UTF_8), true);
        // Replace a running instance (ignore "not loaded").
        boolean bootedOut = false;
        for (String domain : domains(spec)) {
            bootedOut |= ctx.exec("launchctl", "bootout", domain + "/" + label).ok();
        }
        if (bootedOut) {
            ctx.sleep(1000);   // bootout is asynchronous; bootstrap too early fails with error 5
        }
        String domain = bootstrap(spec, plist);
        if (spec.startMode() == StartMode.ON_DEMAND) {
            return;   // loaded, so 'service start' works, but not running
        }
        // Scheduled: outside its window the process exits at once with 0 and launchd leaves it alone.
        kickstart(domain, label, true);
    }

    @Override
    public boolean uninstall(ServiceSpec spec) throws ServiceException {
        Path plist = plistFile(spec);
        String label = ServiceNames.launchdLabel(spec.name());
        boolean installed = ctx.isRegularFile(plist);
        List<String> loaded = loadedDomains(spec);
        if (!installed && loaded.isEmpty()) {
            return false;
        }
        requirePrivileges(spec);
        for (String domain : loaded) {
            bootout(domain, label);
        }
        if (installed) {
            ctx.deleteFile(plist);
        }
        return true;
    }

    @Override
    public void start(ServiceSpec spec) throws ServiceException {
        requireInstalled(spec);
        requirePrivileges(spec);
        String label = ServiceNames.launchdLabel(spec.name());
        List<String> loaded = loadedDomains(spec);
        String domain = loaded.isEmpty() ? bootstrap(spec, plistFile(spec)) : loaded.get(0);
        kickstart(domain, label, false);
    }

    @Override
    public void stop(ServiceSpec spec) throws ServiceException {
        requireInstalled(spec);
        requirePrivileges(spec);
        String label = ServiceNames.launchdLabel(spec.name());
        // KeepAlive would restart a killed process, so stopping means unloading. The
        // plist stays: it is loaded again at the next login/boot or 'service start'.
        // Unloading also drops a scheduled job's StartCalendarInterval, so on macOS a
        // stopped scheduled service does not come back at its next window start.
        for (String domain : loadedDomains(spec)) {
            bootout(domain, label);
        }
    }

    @Override
    public void restart(ServiceSpec spec) throws ServiceException {
        requireInstalled(spec);
        requirePrivileges(spec);
        List<String> loaded = loadedDomains(spec);
        if (loaded.isEmpty()) {
            start(spec);
            return;
        }
        kickstart(loaded.get(0), ServiceNames.launchdLabel(spec.name()), true);
    }

    @Override
    public ServiceStatus status(ServiceSpec spec) throws ServiceException {
        Path plist = plistFile(spec);
        String label = ServiceNames.launchdLabel(spec.name());
        for (String domain : domains(spec)) {
            CommandRunner.Result result = ctx.query("launchctl", "print", domain + "/" + label);
            if (!result.ok()) {
                continue;
            }
            Matcher state = STATE.matcher(result.output());
            Matcher pid = PID.matcher(result.output());
            String stateText = state.find() ? state.group(1) : "unknown";
            String detail = "loaded in " + domain + ", state = " + stateText + (pid.find() ? ", pid " + pid.group(1) : "");
            if (!ctx.isRegularFile(plist)) {
                detail += " (plist " + plist + " is missing)";
            }
            return ServiceStatus.of("running".equals(stateText)
                    ? ServiceStatus.State.RUNNING : ServiceStatus.State.STOPPED, detail);
        }
        if (!ctx.isRegularFile(plist)) {
            return ServiceStatus.of(ServiceStatus.State.NOT_INSTALLED, "no plist at " + plist);
        }
        return ServiceStatus.of(ServiceStatus.State.STOPPED, "not loaded");
    }

    // ------------------------------------------------------------------ helpers

    private List<String> loadedDomains(ServiceSpec spec) throws ServiceException {
        String label = ServiceNames.launchdLabel(spec.name());
        List<String> loaded = new ArrayList<>();
        for (String domain : domains(spec)) {
            if (ctx.query("launchctl", "print", domain + "/" + label).ok()) {
                loaded.add(domain);
            }
        }
        return loaded;
    }

    /** Bootstraps the plist into the first domain that accepts it; returns that domain. */
    private String bootstrap(ServiceSpec spec, Path plist) throws ServiceException {
        List<String> domains = domains(spec);
        StringBuilder failures = new StringBuilder();
        CommandRunner.Result last = null;
        List<String> lastCommand = null;
        for (String domain : domains) {
            List<String> command = List.of("launchctl", "bootstrap", domain, plist.toString());
            CommandRunner.Result result = ctx.exec(command);
            if (result.ok()) {
                return domain;
            }
            if (failures.length() > 0) {
                failures.append('\n');
            }
            failures.append("  ").append(ServiceContext.display(command)).append(" -> exit ")
                    .append(result.exitCode()).append(": ").append(result.output().strip());
            last = result;
            lastCommand = command;
        }
        String next = "Check the plist with: plutil -lint " + Text.sh(plist.toString())
                + "\nand the log: " + logHint(spec)
                + (domains.size() > 1 ? "\nAll attempts:\n" + failures : "");
        throw ServiceException.commandFailed("Loading " + plist + " into launchd", ServiceContext.display(lastCommand),
                last, next);
    }

    /** Unloads a job; a non-zero exit only counts as failure if the job is still loaded. */
    private void bootout(String domain, String label) throws ServiceException {
        List<String> command = List.of("launchctl", "bootout", domain + "/" + label);
        CommandRunner.Result result = ctx.exec(command);
        if (!result.ok() && ctx.query("launchctl", "print", domain + "/" + label).ok()) {
            ServiceContext.check(result, "Stopping " + label, command,
                    "Check 'launchctl print " + domain + "/" + label + "', then try again.");
        }
    }

    private void kickstart(String domain, String label, boolean kill) throws ServiceException {
        List<String> command = new ArrayList<>(List.of("launchctl", "kickstart"));
        if (kill) {
            command.add("-k");
        }
        command.add(domain + "/" + label);
        ServiceContext.check(ctx.exec(command), "Starting " + label, command,
                "Check 'launchctl print " + domain + "/" + label + "' and the service log.");
    }

    private void requireInstalled(ServiceSpec spec) throws ServiceException {
        if (!ctx.isRegularFile(plistFile(spec))) {
            throw new ServiceException("The App Logger service '" + spec.name() + "' (" + spec.scope().id()
                    + " scope) is not installed: " + plistFile(spec) + " does not exist."
                    + "\nInstall it with: " + ctx.hint("install", spec) + " --config FILE");
        }
    }

    private void requirePrivileges(ServiceSpec spec) throws ServiceException {
        if (spec.scope() != Scope.SYSTEM) {
            return;
        }
        ctx.require(ctx.isRoot(), "A system service (LaunchDaemon) needs root privileges. Run:\n  " + ctx.rerun(true)
                + "\nOr install it for your user only with --scope user.");
    }
}
