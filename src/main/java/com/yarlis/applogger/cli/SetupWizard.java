/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.Version;
import com.yarlis.applogger.config.AdHocConfig;
import com.yarlis.applogger.config.ConfigException;
import com.yarlis.applogger.config.ConfigLocator;
import com.yarlis.applogger.config.ConfigParser;
import com.yarlis.applogger.config.Defaults;
import com.yarlis.applogger.config.ServerConfig;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.config.Values;
import com.yarlis.applogger.service.ServiceCli;
import com.yarlis.applogger.tail.Glob;
import com.yarlis.applogger.tail.PathResolver;
import com.yarlis.applogger.util.Platform;
import com.yarlis.applogger.util.RunWindow;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * {@code applogger setup}: the interactive first-run wizard (SPEC §7). Every answer
 * is read from the supplied {@link InputStream}, so the wizard can be scripted.
 */
final class SetupWizard {

    private static final String TOKEN_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    static final int TOKEN_LENGTH = 32;

    /** How the wizard installs a service; replaced in tests so they never touch the real OS. */
    interface ServiceInstaller {
        int run(List<String> args, PrintStream out, PrintStream err);
    }

    static volatile ServiceInstaller serviceInstaller = ServiceCli::run;

    /** Whether this process runs as root / an elevated administrator; replaced in tests. */
    static volatile BooleanSupplier elevated = SetupWizard::detectElevated;

    private final BufferedReader in;
    private final PrintStream out;
    private final PrintStream err;
    private final Path cwd;

    /** End of input: the user closed stdin. */
    private static final class Cancelled extends Exception {
        private static final long serialVersionUID = 1L;

        Cancelled() {
            super(null, null, false, false);
        }
    }

    private record Source(String name, String path, int lines, Duration interval) {
    }

    private SetupWizard(InputStream in, PrintStream out, PrintStream err, Path cwd) {
        Console console = System.console();
        Charset charset = console != null ? console.charset() : Charset.defaultCharset();
        this.in = new BufferedReader(new InputStreamReader(in, charset));
        this.out = out;
        this.err = err;
        this.cwd = cwd;
    }

    static int run(List<String> rawArgs, InputStream in, PrintStream out, PrintStream err) throws Exception {
        Args args = Args.parse(rawArgs, Set.of("config"), Set.of(), Set.of());
        if (!args.positionals().isEmpty()) {
            throw new UsageException("unexpected argument '" + args.positionals().get(0) + "'");
        }
        SetupWizard wizard = new SetupWizard(in, out, err, Path.of("").toAbsolutePath());
        try {
            return wizard.interview(args.value("config"));
        } catch (Cancelled e) {
            out.println();
            err.println("applogger: setup cancelled; nothing was written");
            return Main.FAILURE;
        }
    }

    private int interview(String explicitTarget) throws Exception {
        boolean admin = elevated.getAsBoolean();
        out.println(Version.banner() + " setup");
        out.println("Press Enter to accept the [default] answer.");

        // ---------------------------------------------------------------- sources
        List<Source> sources = new ArrayList<>();
        Set<String> names = new HashSet<>();
        do {
            out.println();
            out.println("Log file " + (sources.size() + 1));
            String path = askPath();
            String name = askName(AdHocConfig.deriveName(path), names);
            int lines = askLines();
            Duration interval = askInterval();
            sources.add(new Source(name, path, lines, interval));
            names.add(name);
        } while (sources.size() < 100 && askYesNo("Add another log file?", false));

        // ---------------------------------------------------------------- server
        out.println();
        int port = askPort();
        out.println();
        out.println("Who may open the dashboard and the API?");
        out.println("  1) Only this machine (127.0.0.1) - recommended");
        out.println("  2) Any machine on the network (0.0.0.0), protected by a generated token");
        boolean everyone = askChoice("Choice", 1, 2) == 2;
        String token = everyone ? newToken() : null;

        // ---------------------------------------------------------------- where to save
        out.println();
        Path target = askTarget(explicitTarget, admin);
        String text = render(sources, port, everyone, token);
        try {
            ConfigParser.parse(text, target);
        } catch (ConfigException e) {
            err.println("applogger: the generated configuration is invalid (please report this):");
            for (ConfigException.Problem p : e.problems()) {
                err.println("  " + p);
            }
            return Main.FAILURE;
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        // Owner-only on POSIX: the file may contain the API token.
        com.yarlis.applogger.util.PrivateFiles.write(target,
                text.replace("\n", System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
        out.println("Saved " + target);
        if (token != null) {
            out.println();
            out.println("API token (also saved in the file; clients send 'Authorization: Bearer <token>'):");
            out.println("  " + token);
        }

        // ---------------------------------------------------------------- run mode
        out.println();
        out.println("How should App Logger run?");
        out.println("  1) Run now in this terminal (stop with Ctrl+C)");
        out.println("  2) Install as a background service for this user (starts when you log in)");
        out.println("  3) Install as a system service (starts at boot; needs administrator/sudo)");
        out.println("  4) Just save the configuration");
        int mode = askChoice("Choice", 1, 4);
        String quoted = "\"" + target + "\"";
        switch (mode) {
            case 1:
                out.println();
                out.println("Starting. Dashboard: http://" + (everyone ? "<this-host>" : "127.0.0.1") + ":" + port + "/");
                return RunCommand.serve(ConfigParser.load(target), err);
            case 2:
                return installService("user", quoted, target, askStart(false));
            case 3:
                if (!admin) {
                    printSystemInstallSteps(target);
                    return Main.OK;
                }
                return installService("system", quoted, target, askStart(true));
            default:
                out.println("Start it any time with:");
                out.println("  applogger run --config " + quoted);
                return Main.OK;
        }
    }

    // ------------------------------------------------------------------ questions

    private String askPath() throws IOException, Cancelled {
        while (true) {
            String answer = ask("Path of the log file (a glob such as /var/log/app/*.log is fine)", null);
            if (answer.isEmpty()) {
                out.println("  Please enter a path.");
                continue;
            }
            String path = absolutize(answer, cwd);
            try {
                if (Glob.isGlob(path)) {
                    Glob.compile(path);
                } else {
                    Path.of(path);
                }
            } catch (IllegalArgumentException e) {
                out.println("  That is not a valid path: " + e.getMessage());
                continue;
            }
            try {
                int found = PathResolver.resolve(path, cwd, true, 50).size();
                if (found == 0) {
                    out.println("  Note: nothing matches this path yet; App Logger will pick it up when it appears.");
                } else if (Glob.isGlob(path)) {
                    out.println("  Matches " + found + " file" + (found == 1 ? "" : "s") + " right now.");
                }
            } catch (IOException e) {
                out.println("  Note: " + e.getMessage());
            }
            return path;
        }
    }

    /** Relative answers are made absolute, because config paths resolve against the config file's directory. */
    static String absolutize(String path, Path cwd) {
        boolean absolute = path.startsWith("/") || path.startsWith("\\") || path.startsWith("~")
                || (path.length() >= 2 && path.charAt(1) == ':' && Character.isLetter(path.charAt(0)));
        if (absolute) {
            return path;
        }
        if (!Glob.isGlob(path)) {
            try {
                return cwd.resolve(path).normalize().toString();
            } catch (InvalidPathException e) {
                return path;
            }
        }
        String sep = cwd.getFileSystem().getSeparator();
        String base = cwd.toString();
        return base.endsWith(sep) ? base + path : base + sep + path;
    }

    private String askName(String suggestion, Set<String> taken) throws IOException, Cancelled {
        String def = suggestion;
        for (int i = 2; taken.contains(def); i++) {
            def = suggestion + "-" + i;
        }
        while (true) {
            String name = ask("Short name for this log (used in URLs)", def);
            if (!SourceConfig.NAME.matcher(name).matches() || name.contains("..")) {
                out.println("  Use 1-64 letters, digits, '.', '_' or '-', starting with a letter or digit.");
            } else if (taken.contains(name)) {
                out.println("  That name is already used.");
            } else {
                return name;
            }
        }
    }

    private int askLines() throws IOException, Cancelled {
        while (true) {
            String answer = ask("How many of the last lines to show", Integer.toString(Defaults.DEFAULT.lines()));
            try {
                return Values.parseInt(answer, Defaults.MIN_LINES, Defaults.MAX_LINES);
            } catch (IllegalArgumentException e) {
                out.println("  " + e.getMessage());
            }
        }
    }

    private Duration askInterval() throws IOException, Cancelled {
        while (true) {
            String answer = ask("How often to re-read it (e.g. 30s, 2m, 1h)",
                    Values.formatDuration(Defaults.DEFAULT.interval()));
            try {
                return Values.parseInterval(answer);
            } catch (IllegalArgumentException e) {
                out.println("  " + e.getMessage());
            }
        }
    }

    private int askPort() throws IOException, Cancelled {
        while (true) {
            String answer = ask("HTTP port", Integer.toString(ServerConfig.DEFAULT_PORT));
            try {
                return Values.parseInt(answer, 1, 65535);
            } catch (IllegalArgumentException e) {
                out.println("  " + e.getMessage());
            }
        }
    }

    private Path askTarget(String explicit, boolean admin) throws IOException, Cancelled {
        Path dir = admin ? Platform.dirs().systemConfig() : Platform.dirs().userConfig();
        String def = explicit != null ? explicit : dir.resolve(ConfigLocator.FILE_NAME).toString();
        while (true) {
            String answer = ask("Save the configuration to", def);
            Path target;
            try {
                String expanded = answer.equals("~") || answer.startsWith("~/") || answer.startsWith("~\\")
                        ? Platform.userHome() + answer.substring(1) : answer;
                target = cwd.resolve(expanded).toAbsolutePath().normalize();
            } catch (InvalidPathException e) {
                out.println("  That is not a valid path.");
                continue;
            }
            if (Files.isDirectory(target)) {
                target = target.resolve(ConfigLocator.FILE_NAME);
            }
            if (Files.exists(target) && !askYesNo(target + " already exists. Overwrite it?", false)) {
                continue;
            }
            return target;
        }
    }

    private int askChoice(String prompt, int def, int max) throws IOException, Cancelled {
        while (true) {
            String answer = ask(prompt, Integer.toString(def));
            try {
                return Values.parseInt(answer, 1, max);
            } catch (IllegalArgumentException e) {
                out.println("  Please answer with a number from 1 to " + max + ".");
            }
        }
    }

    private boolean askYesNo(String prompt, boolean def) throws IOException, Cancelled {
        while (true) {
            String answer = ask(prompt + (def ? " [Y/n]" : " [y/N]"), "").toLowerCase(Locale.ROOT);
            if (answer.isEmpty()) {
                return def;
            }
            if (answer.equals("y") || answer.equals("yes")) {
                return true;
            }
            if (answer.equals("n") || answer.equals("no")) {
                return false;
            }
            out.println("  Please answer y or n.");
        }
    }

    /** Prints the prompt and reads one answer; {@code def} (when not null and not empty) is shown and used for blank input. */
    private String ask(String prompt, String def) throws IOException, Cancelled {
        out.print(prompt + (def == null || def.isEmpty() ? "" : " [" + def + "]") + ": ");
        out.flush();
        String line = in.readLine();
        if (line == null) {
            throw new Cancelled();
        }
        line = line.strip();
        return line.isEmpty() && def != null ? def : line;
    }

    /**
     * When the service runs: always, on demand or inside a time window.
     *
     * @return the options to add to {@code service install}
     */
    private List<String> askStart(boolean system) throws IOException, Cancelled {
        String event = system ? "the machine boots" : "you log in";
        out.println();
        out.println("When should the service run?");
        out.println("  1) Always: start when " + event + " and keep running - recommended");
        out.println("  2) On demand: only when you start it with 'applogger service start'");
        out.println("  3) On a schedule: only during set hours, for example 08:00-18:00 on weekdays");
        switch (askChoice("Choice", 1, 3)) {
            case 2:
                return List.of("--start", "on-demand");
            case 3:
                break;
            default:
                return List.of("--start", "always");
        }
        while (true) {
            String window = ask("Hours to run, as HH:MM-HH:MM on the 24-hour clock", "08:00-18:00");
            String days = ask("Days (mon-fri, mon,wed,sat or daily)", "mon-fri");
            try {
                RunWindow parsed = RunWindow.parse(window, days);
                return List.of("--start", "scheduled", "--window", parsed.window(), "--days", parsed.daysText());
            } catch (IllegalArgumentException e) {
                out.println("  " + Character.toUpperCase(e.getMessage().charAt(0)) + e.getMessage().substring(1) + ".");
            }
        }
    }

    private int installService(String scope, String quoted, Path target, List<String> start) {
        List<String> command = new ArrayList<>(List.of("install", "--scope", scope, "--config", target.toString()));
        command.addAll(start);
        String startText = start.get(1).equals("always") ? "" : " " + String.join(" ", start);
        int rc = serviceInstaller.run(command, out, err);
        if (rc != 0) {
            boolean system = scope.equals("system");
            err.println();
            err.println("The service was not installed. The configuration is saved; to retry, run:");
            String prefix = system && !Platform.isWindows() ? "sudo " : "";
            err.println("  " + prefix + "applogger service install --scope " + scope + " --config " + quoted
                    + startText);
            if (system && Platform.isWindows()) {
                err.println("from a terminal opened with 'Run as administrator'.");
            }
            return Main.FAILURE;
        }
        out.println("Installed. Check it with: applogger service status --scope " + scope);
        return Main.OK;
    }

    // ------------------------------------------------------------------ system service

    /**
     * A system service is only installed from a root-owned configuration file. Without
     * root / elevation the wizard prints the exact steps instead of calling the installer.
     */
    private void printSystemInstallSteps(Path saved) {
        out.println();
        out.println("A system service runs as root/SYSTEM and must use a configuration file owned by an");
        out.println("administrator. Your configuration is saved; to install the service, run:");
        for (String command : systemInstallCommands(saved, Platform.os(), Platform.dirs().systemConfig(),
                launcher())) {
            out.println("  " + command);
        }
    }

    /** The commands that copy {@code saved} to the system config directory and install the system service. */
    static List<String> systemInstallCommands(Path saved, Platform.OS os, Path systemDir, String launcher) {
        Path systemFile = systemDir.resolve(ConfigLocator.FILE_NAME);
        List<String> commands = new ArrayList<>();
        if (os == Platform.OS.WINDOWS) {
            commands.add("# from a terminal opened with 'Run as administrator':");
            commands.add("mkdir \"" + systemDir + "\"");
            commands.add("copy \"" + saved + "\" \"" + systemFile + "\"");
            commands.add(launcher + " service install --scope system --config \"" + systemFile + "\"");
        } else {
            commands.add("sudo mkdir -p \"" + systemDir + "\" && sudo install -m 600 -o root \"" + saved + "\" \""
                    + systemFile + "\"");
            commands.add("sudo " + launcher + " service install --scope system --config \"" + systemFile + "\"");
        }
        return commands;
    }

    /** How the user starts App Logger: the release launcher, else {@code java -jar}, else {@code applogger}. */
    static String launcher() {
        Path home = Platform.appHome();
        if (home != null) {
            return "\"" + home.resolve("bin").resolve(Platform.isWindows() ? "applogger.bat" : "applogger") + "\"";
        }
        if (Platform.runsFromJar()) {
            return "\"" + Platform.javaExecutable() + "\" -jar \"" + Platform.appJar() + "\"";
        }
        return "applogger";
    }

    /** Root on POSIX ({@code user.name} or {@code id -u}), an elevated token on Windows ({@code net session}). */
    static boolean detectElevated() {
        if (!Platform.isWindows() && "root".equals(System.getProperty("user.name"))) {
            return true;
        }
        List<String> command = Platform.isWindows() ? List.of("net", "session") : List.of("id", "-u");
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            byte[] output;
            try (InputStream stdout = process.getInputStream()) {
                output = stdout.readNBytes(4096);
            }
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            if (Platform.isWindows()) {
                return process.exitValue() == 0;
            }
            return process.exitValue() == 0 && new String(output, StandardCharsets.US_ASCII).trim().equals("0");
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ------------------------------------------------------------------ output

    static String newToken() {
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder(TOKEN_LENGTH);
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            sb.append(TOKEN_ALPHABET.charAt(random.nextInt(TOKEN_ALPHABET.length())));
        }
        return sb.toString();
    }

    private static String render(List<Source> sources, int port, boolean everyone, String token) {
        StringBuilder sb = new StringBuilder();
        sb.append("# App Logger configuration, written by 'applogger setup' on ").append(LocalDate.now()).append('\n');
        sb.append("# Values are literal (backslashes are fine); '$$' is a literal '$'.\n");
        sb.append("# Validate after editing with: applogger check --config <this file>\n\n");
        sb.append("[server]\n");
        sb.append("host = ").append(everyone ? "0.0.0.0" : "127.0.0.1").append('\n');
        sb.append("port = ").append(port).append('\n');
        if (token != null) {
            sb.append("token = ").append(token).append('\n');
        }
        for (Source s : sources) {
            sb.append('\n');
            sb.append("[source:").append(s.name()).append("]\n");
            sb.append("path = ").append(escape(s.path())).append('\n');
            sb.append("lines = ").append(s.lines()).append('\n');
            sb.append("interval = ").append(Values.formatDuration(s.interval())).append('\n');
        }
        return sb.toString();
    }

    /** {@code $} must be doubled so the parser does not treat it as a variable. */
    private static String escape(String value) {
        return value.replace("$", "$$");
    }
}
