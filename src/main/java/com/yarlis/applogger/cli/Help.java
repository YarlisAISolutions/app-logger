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
              run      [--config FILE] [--log-file FILE] [--window HH:MM-HH:MM [--days LIST]]
                       or ad hoc: --file PATH [--file PATH...] [--lines N] [--interval D]
                                  [--port P] [--host H] [--token T]
              check    [--config FILE]            Validate config, resolve paths, print a table
              tail     [--config FILE] <source> | --file PATH [--lines N]
                                                  Print the last lines once and exit
              service  <install|uninstall|start|stop|restart|status|print> ...
              start | stop | restart  [--scope user|system] [--name NAME]
                                                  Control the installed background service
                                                  (short for 'service start|stop|restart')
              skill    <list|install|uninstall|show> ...
                                                  Teach AI coding agents to use App Logger
              upgrade  [--check] [--version X.Y.Z]
                                                  Install the newest release in place of this one
                                                  (also: update)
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
                               either form: [--window HH:MM-HH:MM [--days LIST]]

                        Starts the scanner and the HTTP server and runs until stopped (Ctrl+C).

                          --config FILE    configuration file (default: see 'Config lookup' below)
                          --log-file FILE  also write App Logger's own log to FILE
                          --window HH:MM-HH:MM
                                           run only inside this time of day (local time, 24-hour
                                           clock; 22:00-06:00 ends the next day). Outside it nothing
                                           starts; when it ends, App Logger stops. Both exit with 0.
                          --days LIST      days the window starts on: mon-fri, mon,wed,sat or daily
                                           (default daily)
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
            case "start":
            case "stop":
            case "restart":
                return """
                        Usage: applogger start   [--scope user|system] [--name NAME]
                               applogger stop    [--scope user|system] [--name NAME]
                               applogger restart [--scope user|system] [--name NAME]

                        Starts, stops or restarts the background service that
                        'applogger service install' registered. Short for
                        'applogger service start|stop|restart', with the same options,
                        output and exit codes.

                          --scope SCOPE    user (default) or system; system needs root or an
                                           elevated prompt
                          --name NAME      service name (default applogger)

                        No service installed yet? Run 'applogger service install --config FILE'.
                        To run in the foreground instead, use 'applogger run'.
                        """;
            case "skill":
                return """
                        Usage: applogger skill list
                               applogger skill install   [--agent NAME[,NAME...]] [--scope user|project]
                                                         [--dir DIR] [--force] [--dry-run]
                               applogger skill uninstall [--agent NAME[,NAME...]] [--scope user|project]
                                                         [--dir DIR] [--dry-run]
                               applogger skill show

                        Installs the App Logger agent skill, a folder with a SKILL.md in the open
                        Agent Skills format, so AI coding agents know how to install, configure,
                        run and query App Logger. The skill ships inside App Logger: no download.

                          list             show each agent, whether it was found, and its directory
                          install          write the skill; an existing copy is updated
                          uninstall        remove the files install wrote (other files are kept)
                          show             print SKILL.md

                          --agent NAME     claude, codex, cursor, gemini, copilot, agents, all or
                                           auto (default). 'agents' is the shared .agents/skills
                                           directory read by Codex, Cursor, Gemini CLI, GitHub
                                           Copilot and others. 'auto' installs for the agents found
                                           in your home directory, or to 'agents' when none is.
                          --scope SCOPE    user (default): your home directory, every project;
                                           project: the current directory, for this project only
                          --dir DIR        install into this skills directory instead (the skill
                                           becomes DIR/app-logger); not with --agent or --scope
                          --force          write into an existing app-logger folder that is not
                                           the App Logger skill
                          --dry-run        show what would be done, change nothing
                        """;
            case "upgrade":
            case "update":
                return """
                        Usage: applogger upgrade [--check] [--version X.Y.Z] [--base-url URL]
                               applogger update  (the same)

                        Looks up the newest App Logger release and installs it in place of
                        this one. App Logger never checks for updates by itself: only this
                        command contacts the release server.

                          --check          only say whether a newer release exists; change nothing
                          --version X.Y.Z  install this release instead of the newest
                                           (an older one too)
                          --base-url URL   a release mirror: an https URL or a local directory
                                           (default: $APPLOGGER_BASE_URL, else GitHub releases)

                        An install from a release archive on Linux or macOS (the one-line
                        installer, npx or an unpacked archive) is replaced by the installer
                        bundled in App Logger: it downloads the archive for this machine,
                        verifies its SHA-256, checks that it runs, then swaps it in. A
                        conf/applogger.conf in the install directory is kept. A running
                        service keeps using the old version until 'applogger restart'.

                        On Windows, and for a plain JAR, a running program cannot replace
                        itself: the command prints the exact steps instead and exits with 1.

                        Exit codes: 0 up to date, upgraded, or --check; 1 failed or steps to
                        do by hand; 2 usage error.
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
