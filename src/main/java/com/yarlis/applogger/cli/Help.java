/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.Version;
import com.yarlis.applogger.util.Platform;

import java.io.PrintStream;

/** Help and version text. */
final class Help {

    private Help() {
    }

    static final String GENERAL = """
            App Logger - Tail any log. Any app. Any OS.

            Usage: applogger [command] [options]

            Commands:
              setup    [--config FILE]            Interactive first-run wizard
              init     [--config FILE] [--force]  Write an annotated example config
              run      [--config FILE] [--log-file FILE]
                       or ad hoc: --file PATH [--file PATH...] [--lines N] [--interval D]
                                  [--port P] [--host H] [--token T]
              check    [--config FILE]            Validate config, resolve paths, print a table
              tail     [--config FILE] <source> | --file PATH [--lines N]
                                                  Print the last lines once and exit
              service  <install|uninstall|start|stop|restart|status|print> ...
              version                             Print version, Java, OS
              help     [command]

            Without a command: runs when a config file is found, otherwise starts setup.
            Run 'applogger help <command>' for details.
            """;

    static String forCommand(String command) {
        switch (command) {
            case "setup":
                return """
                        Usage: applogger setup [--config FILE]

                        Interactive first-run wizard. Asks for the log files to tail, the HTTP
                        port, who may connect, where to save the configuration and how to run
                        App Logger (foreground, user service, system service, or save only).
                        """;
            case "init":
                return """
                        Usage: applogger init [--config FILE] [--force]

                        Writes an annotated example configuration to FILE (default
                        ./applogger.conf). Refuses to overwrite an existing file unless
                        --force is given.
                        """;
            case "run":
                return """
                        Usage: applogger run [--config FILE] [--log-file FILE]
                               applogger run --file PATH [--file PATH...] [--lines N] [--interval D]
                                             [--port P] [--host H] [--token T]

                        Starts the scanner and the HTTP server and runs until stopped (Ctrl+C).

                          --config FILE    configuration file (default: see 'Config lookup' below)
                          --log-file FILE  also write App Logger's own log to FILE
                          --file PATH      ad hoc: tail PATH (file or glob) without a config file;
                                           may be repeated
                          --lines N        ad hoc: lines per file (default 200)
                          --interval D     ad hoc: scan interval, e.g. 30s, 2m (default 2m)
                          --port P         ad hoc: port (default 8765)
                          --host H         ad hoc: bind address (default 127.0.0.1)
                          --token T        ad hoc: API token (required for a non-loopback host).
                                           Command-line arguments are visible to other local users
                                           in the process list: prefer the APPLOGGER_TOKEN
                                           environment variable, used when --token is absent.

                        Config lookup: --config, $APPLOGGER_CONFIG, ./applogger.conf, the user
                        config directory, the system config directory, <install>/conf.
                        """;
            case "check":
                return """
                        Usage: applogger check [--config FILE]

                        Validates the configuration, resolves every source path and prints a
                        table of the files found. Exit code 2 on configuration errors.
                        """;
            case "tail":
                return """
                        Usage: applogger tail [--config FILE] <source> [--lines N]
                               applogger tail --file PATH [--lines N]

                        Prints the last lines of a configured source, or of PATH, once and exits.
                        """;
            case "service":
                return """
                        Usage: applogger service install   [--scope user|system] [--name NAME] [--config FILE]
                               applogger service uninstall [--scope user|system] [--name NAME]
                               applogger service start|stop|restart|status [--scope ...] [--name NAME]
                               applogger service print     [--scope ...] [--name NAME] [--config FILE]

                        Installs and controls App Logger as an always-on background service
                        (systemd, launchd, Windows Task Scheduler or a native Windows service).
                        """;
            case "version":
                return """
                        Usage: applogger version

                        Prints the App Logger version, the Java runtime and the operating system.
                        """;
            case "help":
                return """
                        Usage: applogger help [command]
                        """;
            default:
                return null;
        }
    }

    static void printVersion(PrintStream out) {
        out.println(Version.banner());
        out.println("Java " + System.getProperty("java.version", "?") + " ("
                + System.getProperty("java.vendor", "?") + ")");
        out.println("OS   " + Platform.describe());
    }

    /** Prints {@code text}, converting {@code \n} to the platform line separator. */
    static void print(PrintStream out, String text) {
        String body = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
        for (String line : body.split("\n", -1)) {
            out.println(line);
        }
    }
}
