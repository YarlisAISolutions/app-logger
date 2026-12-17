/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigException;
import com.yarlis.applogger.config.ConfigLocator;
import com.yarlis.applogger.config.ConfigParser;
import com.yarlis.applogger.service.ServiceCli;
import com.yarlis.applogger.util.Log;

import java.io.Console;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Command-line entry point (SPEC §7). Exit codes: 0 success, 1 runtime failure,
 * 2 usage or configuration error.
 */
public final class Main {

    /** Success. */
    public static final int OK = 0;
    /** Runtime failure. */
    public static final int FAILURE = 1;
    /** Usage or configuration error. */
    public static final int USAGE = 2;

    private static final Set<String> HELP = Set.of("--help", "-h");

    private Main() {
    }

    public static void main(String[] args) {
        useUtf8Console();
        int code = execute(args, System.in, System.out, System.err);
        if (!RunCommand.shuttingDown()) {
            System.exit(code);
        }
    }

    /**
     * Runs a command without ever exiting the JVM. {@code run} blocks until the
     * application is closed.
     *
     * @return the process exit code
     */
    public static int execute(String[] args, InputStream in, PrintStream out, PrintStream err) {
        List<String> list = Arrays.asList(args == null ? new String[0] : args);
        try {
            if (list.isEmpty()) {
                return noArguments(in, out, err);
            }
            String command = list.get(0);
            List<String> rest = list.subList(1, list.size());
            if (command.equals("--version") || command.equals("-V")) {
                Help.printVersion(out);
                return OK;
            }
            if (HELP.contains(command)) {
                Help.print(out, Help.GENERAL);
                return OK;
            }
            if (command.startsWith("-")) {
                // "applogger --file x.log" is shorthand for "applogger run --file x.log"
                return dispatch("run", list, in, out, err);
            }
            return dispatch(command, rest, in, out, err);
        } catch (UsageException e) {
            err.println("applogger: " + e.getMessage());
            err.println("Run 'applogger help' for usage.");
            return USAGE;
        } catch (ConfigException e) {
            err.println("applogger: configuration error");
            for (ConfigException.Problem problem : e.problems()) {
                err.println("  " + problem);
            }
            return USAGE;
        } catch (Exception e) {
            err.println("applogger: " + Log.describe(e));
            return FAILURE;
        } catch (OutOfMemoryError e) {
            err.println("applogger: out of memory. Lower 'lines' or 'max-scan-bytes' for the source, or give"
                    + " the JVM more heap (APPLOGGER_JAVA_OPTS=-Xmx512m).");
            return FAILURE;
        }
    }

    /**
     * Makes standard output and error UTF-8 on Unix-like systems. Since Java 18 the JVM
     * derives the console encoding from the locale, and under the {@code C}/{@code POSIX}
     * locale (cron, systemd, containers) that is US-ASCII: every non-ASCII character of a
     * log line would print as {@code ?}. Windows consoles keep their own code page.
     */
    private static void useUtf8Console() {
        if (com.yarlis.applogger.util.Platform.isWindows()) {
            return;
        }
        try {
            System.setOut(new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                    java.nio.charset.StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), true,
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (RuntimeException ignored) {
            // keep the JVM's streams
        }
    }

    private static int dispatch(String command, List<String> rest, InputStream in, PrintStream out, PrintStream err)
            throws Exception {
        if (!command.equals("service") && !command.equals("help") && rest.stream().anyMatch(HELP::contains)) {
            String text = Help.forCommand(command);
            if (text == null) {
                throw new UsageException("unknown command '" + command + "'");
            }
            Help.print(out, text);
            return OK;
        }
        switch (command) {
            case "run":
                return RunCommand.run(rest, out, err);
            case "check":
                return CheckCommand.run(rest, out, err);
            case "tail":
                return TailCommand.run(rest, out, err);
            case "init":
                return InitCommand.run(rest, out, err);
            case "setup":
                return SetupWizard.run(rest, in, out, err);
            case "service":
                return ServiceCli.run(List.copyOf(rest), out, err);
            case "start":
            case "stop":
            case "restart": {
                // Shortcuts for "service start|stop|restart" with the same options.
                List<String> serviceArgs = new ArrayList<>(rest.size() + 1);
                serviceArgs.add(command);
                serviceArgs.addAll(rest);
                return ServiceCli.run(List.copyOf(serviceArgs), out, err);
            }
            case "skill":
                return SkillCommand.run(rest, out, err);
            case "upgrade":
            case "update":
                return UpgradeCommand.run(rest, out, err);
            case "version":
                if (!rest.isEmpty()) {
                    throw new UsageException("'version' takes no arguments");
                }
                Help.printVersion(out);
                return OK;
            case "help":
                return help(rest, out);
            default:
                throw new UsageException("unknown command '" + command + "'");
        }
    }

    private static int help(List<String> rest, PrintStream out) throws UsageException {
        if (rest.isEmpty()) {
            Help.print(out, Help.GENERAL);
            return OK;
        }
        if (rest.size() > 1) {
            throw new UsageException("'help' takes at most one command name");
        }
        if (rest.get(0).equals("service")) {
            return ServiceCli.run(List.of("help"), out, out);   // the service module owns its full help text
        }
        String text = Help.forCommand(rest.get(0));
        if (text == null) {
            throw new UsageException("unknown command '" + rest.get(0) + "'");
        }
        Help.print(out, text);
        return OK;
    }

    private static int noArguments(InputStream in, PrintStream out, PrintStream err) throws Exception {
        if (ConfigLocator.find(null).isPresent()) {
            return RunCommand.run(List.of(), out, err);
        }
        if (interactive()) {
            return SetupWizard.run(List.of(), in, out, err);
        }
        Help.print(err, Help.GENERAL);
        return USAGE;
    }

    /**
     * True when stdin/stdout are a terminal. On Java 22+ {@code System.console()} is
     * non-null even when redirected, so {@code Console.isTerminal()} is consulted when present.
     */
    static boolean interactive() {
        Console console = System.console();
        if (console == null) {
            return false;
        }
        try {
            Method isTerminal = Console.class.getMethod("isTerminal");
            return Boolean.TRUE.equals(isTerminal.invoke(console));
        } catch (NoSuchMethodException e) {
            return true;   // Java 17-21: a non-null console is a terminal
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Finds and loads the configuration.
     *
     * @throws UsageException  when no configuration file can be found
     * @throws ConfigException when it is invalid
     */
    static Config loadConfig(String explicit) throws UsageException, ConfigException {
        Optional<Path> file = ConfigLocator.find(explicit);
        if (file.isEmpty()) {
            StringBuilder sb = new StringBuilder("no configuration file found. Looked for:");
            for (Path candidate : ConfigLocator.candidates()) {
                sb.append(System.lineSeparator()).append("  ").append(candidate);
            }
            sb.append(System.lineSeparator())
                    .append("Create one with 'applogger setup' or 'applogger init', or pass --config FILE.");
            throw new UsageException(sb.toString());
        }
        return ConfigParser.load(file.get());
    }
}
