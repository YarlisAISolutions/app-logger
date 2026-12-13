/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.App;
import com.yarlis.applogger.service.windows.NativeServiceHost;
import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;
import com.yarlis.applogger.util.RunWindow;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code applogger service ...}: install, control and inspect App Logger as a
 * background service. See docs/SPEC.md section 8.
 */
public final class ServiceCli {

    /** {@code status} exit code: installed but not running. */
    public static final int EXIT_STOPPED = 3;
    /** {@code status} exit code: not installed. */
    public static final int EXIT_NOT_INSTALLED = 4;

    static final String USAGE = String.join("\n",
            "Usage: applogger service <command> [options]",
            "",
            "Run App Logger in the background as an OS service (systemd on Linux, launchd on",
            "macOS, a Windows service or Task Scheduler on Windows). It can run always (from",
            "boot or login), only when you start it, or inside a daily time window.",
            "",
            "Commands:",
            "  install    Write the service definition and, unless --start on-demand, start it now",
            "  uninstall  Stop the service and remove its definition",
            "  start      Start the installed service",
            "  stop       Stop the service (always/scheduled: it starts again at the next boot,",
            "             login or window start; on macOS not at a window start)",
            "  restart    Restart the service",
            "  status     Show state, definition and log location",
            "             (exit code 0 running, 3 stopped, 4 not installed)",
            "  print      Show the definition 'install' would write; change nothing",
            "  help       Show this help",
            "",
            "Options:",
            "  --scope user|system      user (default): runs as you, starts at login;",
            "                           system: starts at boot, needs root / an elevated prompt",
            "  --name NAME              service name (default applogger), to run several instances",
            "  --config FILE            config file for install and print",
            "                           (default: the same lookup as 'applogger run')",
            "  --start always|on-demand|scheduled",
            "                           with install and print, when the service runs:",
            "                           always (default): from boot or login, restarted if it stops;",
            "                           on-demand: only after 'applogger service start', until it is",
            "                           stopped or the machine restarts;",
            "                           scheduled: inside --window on --days, exits when the window ends",
            "  --window HH:MM-HH:MM     run window for --start scheduled, local time, 24-hour clock;",
            "                           an end before the start means the next day (22:00-06:00)",
            "  --days LIST              days the window starts on: mon-fri, mon,wed,sat or daily (default)",
            "  --mode auto|native|task  Windows only: auto (default), a native Windows service",
            "                           (system scope, Java 22+) or a Task Scheduler task",
            "  --run-as USER[:GROUP]    Linux/macOS system scope: run as this account (default root)",
            "  --force                  with install: install a system service even though its files",
            "                           are not root-owned (not recommended)",
            "  --dry-run                with install: show what would be done, change nothing",
            "",
            "Exit codes: 0 success, 1 failure, 2 usage or config error.",
            "");

    private static final Set<String> COMMANDS = Set.of(
            "install", "uninstall", "start", "stop", "restart", "status", "print", "run-native", "help");
    private static final Set<String> VALUE_OPTIONS =
            Set.of("--scope", "--name", "--config", "--mode", "--log-file", "--run-as", "--start", "--window", "--days");
    private static final Set<String> DEFINITION_ONLY = Set.of("--run-as", "--start", "--window", "--days");
    private static final Pattern ACCOUNT = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]{0,31}");

    private ServiceCli() {
    }

    /**
     * Runs {@code applogger service <args...>}.
     *
     * @param args everything after the word {@code service}
     * @return process exit code: 0 success, 1 runtime failure, 2 usage error;
     *         {@code status} also returns 3 (stopped) and 4 (not installed)
     */
    public static int run(List<String> args, PrintStream out, PrintStream err) {
        return run(args, out, err, ServiceContext.detect());
    }

    /** Test seam: the same, against a given machine. */
    static int run(List<String> args, PrintStream out, PrintStream err, ServiceContext ctx) {
        try {
            return execute(args == null ? List.of() : args, out, err, ctx);
        } catch (ServiceException e) {
            err.println("error: " + e.getMessage());
            if (e.exitCode() == ServiceException.USAGE && e.getMessage().startsWith("Usage")) {
                err.println(USAGE);
            }
            return e.exitCode();
        } catch (RuntimeException e) {
            Log.error("service command failed", e);
            err.println("error: unexpected failure: " + Log.describe(e)
                    + "\nRun again with the log level set to debug for details, and report it if it persists.");
            return 1;
        }
    }

    // ------------------------------------------------------------------ parsing

    /** Parsed options. */
    static final class Options {
        Scope scope = Scope.USER;
        String name = ServiceNames.DEFAULT;
        String config;
        String logFile;
        ServiceManagers.Mode mode = ServiceManagers.Mode.AUTO;
        boolean modeGiven;
        boolean dryRun;
        boolean force;
        boolean help;
        String runAsUser;
        String runAsGroup;
        StartMode start;
        String window;
        String days;
        /** Set by {@link #resolveStart}: the window of a scheduled service. */
        RunWindow runWindow;

        StartMode startMode() {
            return start == null ? StartMode.ALWAYS : start;
        }
    }

    /**
     * Checks {@code --start}, {@code --window} and {@code --days} against each other.
     * {@code --window} alone means scheduled.
     */
    static void resolveStart(Options options) throws ServiceException {
        if (options.start == null && options.window != null) {
            options.start = StartMode.SCHEDULED;
        }
        if (options.startMode() != StartMode.SCHEDULED) {
            if (options.window != null || options.days != null) {
                if (options.start == null) {
                    throw usage("--days needs --window HH:MM-HH:MM, for example"
                            + " --window 08:00-18:00 --days mon-fri.");
                }
                throw usage((options.window != null ? "--window" : "--days") + " only applies to --start scheduled"
                        + " (given: --start " + options.startMode().id() + ").");
            }
            return;
        }
        if (options.window == null) {
            throw usage("--start scheduled needs --window HH:MM-HH:MM, for example"
                    + " --window 08:00-18:00 --days mon-fri.");
        }
        try {
            options.runWindow = RunWindow.parse(options.window, options.days);
        } catch (IllegalArgumentException e) {
            throw usage(Character.toUpperCase(e.getMessage().charAt(0)) + e.getMessage().substring(1) + ".");
        }
    }

    static Options parse(String command, List<String> args) throws ServiceException {
        Options options = new Options();
        Map<String, String> seen = new HashMap<>();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (arg.equals("-h") || arg.equals("--help")) {
                options.help = true;
                continue;
            }
            if (!arg.startsWith("--")) {
                throw usage("Unexpected argument '" + arg + "' for 'service " + command + "'.");
            }
            int eq = arg.indexOf('=');
            String name = eq < 0 ? arg : arg.substring(0, eq);
            String value = null;
            if (name.equals("--force")) {
                if (eq >= 0) {
                    throw usage("--force takes no value.");
                }
                if (!command.equals("install")) {
                    throw usage("--force is only valid with 'service install'.");
                }
                options.force = true;
                continue;
            }
            if (name.equals("--dry-run")) {
                if (eq >= 0) {
                    throw usage("--dry-run takes no value.");
                }
                if (!command.equals("install")) {
                    throw usage("--dry-run is only valid with 'service install'.");
                }
                options.dryRun = true;
                continue;
            }
            boolean allowed = VALUE_OPTIONS.contains(name)
                    && (command.equals("run-native") ? !name.equals("--scope") && !name.equals("--mode")
                    && !DEFINITION_ONLY.contains(name) : !name.equals("--log-file"));
            if (DEFINITION_ONLY.contains(name) && allowed && !command.equals("install") && !command.equals("print")) {
                throw usage(name + " is only valid with 'service install' and 'service print'.");
            }
            if (!allowed) {
                throw usage("Unknown option '" + name + "' for 'service " + command + "'.");
            }
            if (eq >= 0) {
                value = arg.substring(eq + 1);
            } else if (i + 1 < args.size()) {
                value = args.get(++i);
            }
            if (value == null || value.isEmpty()) {
                throw usage("Option " + name + " needs a value.");
            }
            if (seen.put(name, value) != null) {
                throw usage("Option " + name + " was given more than once.");
            }
            switch (name) {
                case "--scope":
                    options.scope = Scope.parse(value);
                    if (options.scope == null) {
                        throw usage("Invalid --scope '" + value + "': use user or system.");
                    }
                    break;
                case "--name":
                    if (command.equals("run-native")) {
                        // The Windows service name (AppLogger-<name>), not the short name.
                        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                            throw usage("Invalid Windows service name '" + value + "'.");
                        }
                        options.name = value;
                    } else {
                        options.name = ServiceNames.validate(value);
                    }
                    break;
                case "--config":
                    options.config = value;
                    break;
                case "--log-file":
                    options.logFile = value;
                    break;
                case "--run-as": {
                    int colon = value.indexOf(':');
                    String user = colon < 0 ? value : value.substring(0, colon);
                    String group = colon < 0 ? null : value.substring(colon + 1);
                    if (!ACCOUNT.matcher(user).matches() || (group != null && !ACCOUNT.matcher(group).matches())) {
                        throw usage("Invalid --run-as '" + value + "': use USER or USER:GROUP"
                                + " (letters, digits, _ . -, starting with a letter or _; at most 32 characters each).");
                    }
                    options.runAsUser = user;
                    options.runAsGroup = group;
                    break;
                }
                case "--start":
                    options.start = StartMode.parse(value);
                    if (options.start == null) {
                        throw usage("Invalid --start '" + value + "': use always, on-demand or scheduled.");
                    }
                    break;
                case "--window":
                    options.window = value;
                    break;
                case "--days":
                    options.days = value;
                    break;
                case "--mode":
                    options.mode = ServiceManagers.Mode.parse(value);
                    options.modeGiven = true;
                    if (options.mode == null) {
                        throw usage("Invalid --mode '" + value + "': use auto, native or task.");
                    }
                    break;
                default:
                    throw usage("Unknown option '" + name + "'.");
            }
        }
        resolveStart(options);
        return options;
    }

    private static ServiceException usage(String message) {
        return ServiceException.usage(message + "\nSee 'applogger service help'.");
    }

    // ------------------------------------------------------------------ commands

    private static int execute(List<String> args, PrintStream out, PrintStream err, ServiceContext ctx)
            throws ServiceException {
        if (args.isEmpty()) {
            err.println("error: missing service command.");
            err.println(USAGE);
            return 2;
        }
        String command = args.get(0);
        if (command.equals("help") || command.equals("--help") || command.equals("-h")) {
            out.println(USAGE);
            return 0;
        }
        if (!COMMANDS.contains(command)) {
            err.println("error: unknown service command '" + command + "'.");
            err.println(USAGE);
            return 2;
        }
        Options options = parse(command, args.subList(1, args.size()));
        if (options.help) {
            out.println(USAGE);
            return 0;
        }
        if (command.equals("run-native")) {
            return runNative(options, out, err);
        }
        ctx.invocation = new ArrayList<>();
        ctx.invocation.add("service");
        ctx.invocation.addAll(args);
        if (options.runAsUser != null && (ctx.os == Platform.OS.WINDOWS || options.scope != Scope.SYSTEM)) {
            throw usage("--run-as needs --scope system on Linux or macOS. "
                    + (ctx.os == Platform.OS.WINDOWS ? "On Windows a system service always runs as LocalSystem."
                    : "A user service always runs as you."));
        }
        if (options.modeGiven && ctx.os != Platform.OS.WINDOWS) {
            err.println("note: --mode applies to Windows only; ignored on " + ctx.osName() + ".");
        }
        switch (command) {
            case "install":
                return install(options, out, err, ctx);
            case "print":
                return print(options, out, err, ctx);
            case "status":
                return status(options, out, ctx);
            case "uninstall":
                return uninstall(options, out, ctx);
            default:
                return control(command, options, out, ctx);
        }
    }

    private static int install(Options options, PrintStream out, PrintStream err, ServiceContext ctx)
            throws ServiceException {
        if (ctx.os == Platform.OS.OTHER) {
            Path config = ConfigLookup.find(ctx, options.config, options.scope);
            err.println("error: automatic service install supports systemd (Linux), launchd (macOS) and Windows,"
                    + " not " + ctx.osName() + ".");
            err.println("Run App Logger in the background yourself, for example:");
            err.print(NohupRecipe.render(spec(ctx, options, config)));
            return 1;
        }
        Path config = ConfigLookup.require(ctx, options.config, options.scope);
        if (!ctx.runsFromJar) {
            String message = "App Logger is running from " + (ctx.appJar == null ? "an unknown location" : ctx.appJar)
                    + ", not from a JAR file, and a service needs a stable JAR to start."
                    + "\nBuild the JAR (java build/Build.java jar) and run 'java -jar out/applogger.jar service install ...',"
                    + " or use a release archive (bin/applogger service install ...).";
            if (!options.dryRun) {
                throw new ServiceException(message);
            }
        }
        ServiceSpec spec = secure(ctx, options, spec(ctx, options, config), err, !options.dryRun && !options.force);
        spec.validateForDefinition();
        ServiceManager manager = ServiceManagers.select(ctx, options.scope, options.mode, true, spec);
        ServiceManager superseded = ServiceManagers.supersededWindows(ctx, manager, spec);

        if (options.dryRun) {
            ctx.dryRun = true;
            ctx.dryOut = out;
            out.println("Dry run: nothing will be changed.");
            out.println("Service:    " + spec.name() + " (" + options.scope.id() + " scope, "
                    + manager.mechanism(spec) + ")");
            out.println("Definition: " + manager.definitionLocation(spec));
            out.println("Config:     " + spec.configFile());
            out.println("Runs as:    " + account(ctx, spec));
            out.println("Starts:     " + startSummary(ctx, spec));
            if (superseded != null) {
                out.println("Replaces:   the existing " + superseded.mechanism(spec) + " "
                        + superseded.definitionLocation(spec));
            }
            if (!ctx.runsFromJar) {
                out.println("note: not running from a JAR file; a real install would refuse.");
            }
            out.println("--- definition ---");
            out.print(withNewline(manager.describe(spec)));
            out.println("--- steps ---");
            if (superseded != null) {
                superseded.uninstall(spec);
            }
            manager.install(spec);
            return 0;
        }

        if (superseded != null) {
            superseded.uninstall(spec);
            out.println("Removed the existing " + superseded.mechanism(spec) + " "
                    + superseded.definitionLocation(spec) + ": this install replaces it.");
        }
        try {
            manager.install(spec);
        } catch (ServiceException e) {
            if (superseded != null) {
                out.println("The previous " + superseded.mechanism(spec) + " is already removed and nothing"
                        + " replaced it. Fix the problem below and run install again.");
            }
            throw e;
        }
        out.println("Installed App Logger service '" + spec.name() + "' as a " + manager.mechanism(spec)
                + (spec.startMode() == StartMode.ON_DEMAND ? ". It is not running." : " and started it."));
        out.println("  Starts:     " + startSummary(ctx, spec));
        if (spec.startMode() == StartMode.ON_DEMAND) {
            out.println("  Start:      " + ctx.hint("start", spec));
        }
        out.println("  Definition: " + manager.definitionLocation(spec));
        out.println("  Config:     " + spec.configFile());
        out.println("  Runs as:    " + account(ctx, spec));
        out.println("  Logs:       " + manager.logHint(spec));
        out.println("  Health:     " + ConfigLookup.serverUrl(config) + "/api/v1/health");
        out.println("  Status:     " + ctx.hint("status", spec));
        out.println("  Uninstall:  " + ctx.hint("uninstall", spec));
        for (String note : manager.postInstallNotes(spec)) {
            out.println("Note: " + note);
        }
        if (spec.runAsUser() != null) {
            out.println("Note: account " + spec.runAsUser() + " must be able to read " + spec.configFile()
                    + " and every log file the config names"
                    + (spec.logFile() != null ? ", and to write " + spec.logFile() : "") + ".");
        }
        return 0;
    }

    /** One line saying when the service runs, for output. */
    static String startSummary(ServiceContext ctx, ServiceSpec spec) {
        String event = spec.scope() == Scope.SYSTEM ? "boot" : "login";
        switch (spec.startMode()) {
            case ON_DEMAND:
                return "on demand: only when you start it, until it is stopped or the machine restarts"
                        + " (not at " + event + ")";
            case SCHEDULED:
                return "scheduled: runs " + spec.window().describe() + ", local time; started at the window"
                        + " start and at " + event + ", exits when the window ends";
            default:
                return "always: at " + event + ", and again if it stops unexpectedly";
        }
    }

    /** The account the service runs as, for output. */
    static String account(ServiceContext ctx, ServiceSpec spec) {
        if (spec.scope() == Scope.SYSTEM) {
            if (ctx.os == Platform.OS.WINDOWS) {
                return "LocalSystem";
            }
            if (spec.runAsUser() == null) {
                return "root";
            }
            return spec.runAsUser() + (spec.runAsGroup() == null ? "" : ":" + spec.runAsGroup());
        }
        return ctx.userName == null || ctx.userName.isBlank() ? "your user account" : ctx.userName + " (you)";
    }

    /**
     * System scope: only trust files that only root/Administrators can change. On
     * Unix the java, JAR and config (and every directory above them) must be
     * root-owned and not writable by others, and the definition gets their real
     * paths; on Windows risky locations produce warnings.
     *
     * @param enforce refuse (instead of warning) when a Unix file is not trusted
     */
    static ServiceSpec secure(ServiceContext ctx, Options options, ServiceSpec spec, PrintStream err, boolean enforce)
            throws ServiceException {
        if (spec.scope() != Scope.SYSTEM) {
            return spec;
        }
        if (ctx.os == Platform.OS.WINDOWS) {
            for (String warning : WindowsTrust.warnings(ctx::env, spec.java(), spec.appJar(), spec.configFile())) {
                err.println(warning);
            }
            return spec;
        }
        boolean mac = ctx.os == Platform.OS.MACOS;
        PosixTrust.Result result = PosixTrust.check(ctx.facts, mac, spec.java(), spec.appJar(), spec.configFile());
        if (!result.trusted()) {
            if (enforce) {
                throw new ServiceException(PosixTrust.report(result, mac, false));
            }
            err.println(PosixTrust.report(result, mac, true));
        }
        return spec.withPaths(result.java(), result.jar(), result.config());
    }

    private static int print(Options options, PrintStream out, PrintStream err, ServiceContext ctx)
            throws ServiceException {
        Path config = ConfigLookup.find(ctx, options.config, options.scope);
        if (config == null) {
            config = options.scope == Scope.SYSTEM
                    ? ctx.dirs().systemConfig().resolve(ConfigLookup.FILE_NAME)
                    : ctx.cwd.resolve(ConfigLookup.FILE_NAME);
            err.println("note: no config file found; showing " + config + " as a placeholder (use --config FILE).");
        }
        if (!ctx.runsFromJar) {
            err.println("note: App Logger is not running from a JAR file (" + ctx.appJar
                    + "); 'install' would refuse. Build the JAR or use a release archive.");
        }
        ServiceSpec spec = spec(ctx, options, config);
        if (ctx.isRegularFile(config) || java.nio.file.Files.isRegularFile(config)) {
            spec = secure(ctx, options, spec, err, false);
        }
        spec.validateForDefinition();
        ServiceManager manager = ServiceManagers.select(ctx, options.scope, options.mode, true, spec);
        if (manager == null) {
            out.print(NohupRecipe.render(spec));
            return 0;
        }
        err.println("# " + manager.mechanism(spec) + " - " + manager.definitionLocation(spec));
        out.print(withNewline(manager.describe(spec)));
        return 0;
    }

    private static int status(Options options, PrintStream out, ServiceContext ctx) throws ServiceException {
        Path config = ConfigLookup.find(ctx, options.config, options.scope);
        ServiceSpec spec = spec(ctx, options, config);
        ServiceManager manager = requireSupported(ctx, options, spec);
        ServiceStatus status = manager.status(spec);
        out.println("App Logger service '" + spec.name() + "' (" + options.scope.id() + " scope, "
                + manager.mechanism(spec) + ")");
        out.println("  State:      " + status.label() + (status.detail().isEmpty() ? "" : " (" + status.detail() + ")"));
        out.println("  Definition: " + manager.definitionLocation(spec));
        if (status.state() == ServiceStatus.State.NOT_INSTALLED) {
            out.println("  Install:    " + ctx.hint("install", spec) + " --config FILE");
            return EXIT_NOT_INSTALLED;
        }
        out.println("  Logs:       " + manager.logHint(spec));
        out.println("  Health:     check " + ConfigLookup.serverUrl(config) + "/api/v1/health"
                + (config == null ? " (default address; yours may differ)" : ""));
        switch (status.state()) {
            case RUNNING:
                return 0;
            case STOPPED:
                return EXIT_STOPPED;
            default:
                return 1;
        }
    }

    private static int uninstall(Options options, PrintStream out, ServiceContext ctx) throws ServiceException {
        ServiceSpec spec = spec(ctx, options, null);
        ServiceManager manager = requireSupported(ctx, options, spec);
        if (manager.uninstall(spec)) {
            out.println("Uninstalled App Logger service '" + spec.name() + "' (" + manager.mechanism(spec) + ").");
            out.println("Your config file and logs were left in place.");
        } else {
            out.println("App Logger service '" + spec.name() + "' (" + options.scope.id()
                    + " scope) is not installed; nothing to do.");
        }
        return 0;
    }

    private static int control(String command, Options options, PrintStream out, ServiceContext ctx)
            throws ServiceException {
        ServiceSpec spec = spec(ctx, options, null);
        ServiceManager manager = requireSupported(ctx, options, spec);
        switch (command) {
            case "start":
                manager.start(spec);
                out.println("Started App Logger service '" + spec.name() + "'.");
                break;
            case "stop":
                manager.stop(spec);
                out.println("Stopped App Logger service '" + spec.name() + "'.");
                break;
            default:
                manager.restart(spec);
                out.println("Restarted App Logger service '" + spec.name() + "'.");
                break;
        }
        return 0;
    }

    private static ServiceManager requireSupported(ServiceContext ctx, Options options, ServiceSpec spec)
            throws ServiceException {
        ServiceManager manager = ServiceManagers.select(ctx, options.scope, options.mode, false, spec);
        if (manager == null) {
            throw new ServiceException("Service management supports systemd (Linux), launchd (macOS) and Windows,"
                    + " not " + ctx.osName() + ". See 'applogger service print' for a manual recipe.");
        }
        return manager;
    }

    /** Builds the spec for this machine; {@code config} may be null for control commands. */
    static ServiceSpec spec(ServiceContext ctx, Options options, Path config) {
        Platform.Dirs dirs = ctx.dirs();
        Path logDir = options.scope == Scope.SYSTEM ? dirs.systemLogs() : dirs.userLogs();
        Path logFile = ctx.os == Platform.OS.LINUX ? null : logDir.resolve(options.name + ".log");
        Path workingDir = config != null && config.getParent() != null ? config.getParent() : ctx.home;
        return new ServiceSpec(options.name, options.scope, ctx.java, ctx.javaw, Platform.defaultJvmArgs(),
                ctx.appJar, config, logFile, workingDir, ServiceSpec.describeName(options.name),
                options.runAsUser, options.runAsGroup, options.startMode(), options.runWindow);
    }

    // ------------------------------------------------------------------ hidden: run-native

    /**
     * {@code service run-native --name <svc> --config <file> [--log-file <file>]}: the
     * process the Service Control Manager starts. Blocks until the service is stopped.
     */
    private static int runNative(Options options, PrintStream out, PrintStream err) throws ServiceException {
        if (!NativeServiceHost.isSupported()) {
            err.println("error: 'service run-native' hosts App Logger as a native Windows service and needs Windows"
                    + " with Java 22 or newer (this is " + Platform.describe() + ", Java " + Platform.javaFeatureVersion()
                    + "). It is started by the Service Control Manager, not by hand; use 'applogger run' instead.");
            return 1;
        }
        String name = options.name;
        if (options.config == null) {
            throw usage("service run-native needs --config FILE.");
        }
        Path config = Path.of(options.config).toAbsolutePath().normalize();
        if (options.logFile != null) {
            Log.pinFile(Path.of(options.logFile).toAbsolutePath().normalize());
        }
        Log.setConsole(false);   // a service has no console
        if (!Files.isRegularFile(config)) {
            Log.error("config file not found: " + config);
        }
        Log.info("starting as Windows service " + name);
        return NativeServiceHost.run(name, () -> App.start(config));
    }

    private static String withNewline(String text) {
        return text.endsWith("\n") ? text : text + "\n";
    }
}
