/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.service.windows.NativeServiceHost;
import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The machine as seen by the service managers: OS, user, environment, file system
 * and external commands. The real one is {@link #detect()}; tests replace any part
 * (OS, runner, home directory, environment, elevation, file-system root ...), which is
 * how every OS is exercised on every OS.
 *
 * <p>In dry-run mode state-changing commands and file writes are printed instead of
 * performed; read-only queries still run.
 */
final class ServiceContext {

    Platform.OS os = Platform.os();
    Path home = Platform.userHome();
    Function<String, String> env = System::getenv;
    Path cwd = Path.of("").toAbsolutePath();
    CommandRunner runner = new ProcessCommandRunner();
    /** When set, absolute paths outside {@link #home} are redirected below this directory (tests). */
    Path fsRoot;
    Path java = Platform.javaExecutable();
    Path javaw = Platform.javawExecutable();
    Path appJar = Platform.appJar();
    Path appHome = Platform.appHome();
    boolean runsFromJar = Platform.runsFromJar();
    boolean nativeSupported = NativeServiceHost.isSupported();
    /** Overrides the root / elevated-administrator check when non-null. */
    Boolean elevated;
    /** Overrides systemd detection when non-null. */
    Boolean systemd;
    String userName = System.getProperty("user.name", "");
    Path tempDir = Path.of(System.getProperty("java.io.tmpdir", "."));
    /** Pauses between dependent steps; replaced by a no-op in tests. */
    Sleeper sleeper = millis -> Thread.sleep(millis);
    /** The {@code service ...} arguments as typed, used to print an exact re-run command. */
    List<String> invocation = List.of();

    /** Ownership facts for the system-scope trust check (tests: a map). */
    FileFacts facts = FileFacts.REAL;
    /** Whether a helper program exists at an absolute path (see {@link Programs}). */
    Predicate<Path> programExists = path -> Files.isRegularFile(real(path));

    boolean dryRun;
    PrintStream dryOut;

    private String uid;
    private String windowsUser;

    /** Pause abstraction. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** The real machine. */
    static ServiceContext detect() {
        return new ServiceContext();
    }

    Platform.Dirs dirs() {
        return Platform.dirs(os, env, home);
    }

    String env(String name) {
        String value = env == null ? null : env.apply(name);
        return value == null || value.isBlank() ? null : value;
    }

    // ------------------------------------------------------------------ files

    /**
     * Where a logical path really lives: identity, unless {@link #fsRoot} is set (tests),
     * in which case the machine-wide locations {@code /etc/...}, {@code /Library/...},
     * {@code /usr/...} and {@code /bin/...} are redirected below it.
     */
    Path real(Path logical) {
        if (fsRoot == null) {
            return logical;
        }
        String text = Text.unixPath(logical);
        if (!text.startsWith("/etc/") && !text.startsWith("/Library/") && !text.startsWith("/usr/")
                && !text.startsWith("/bin/")) {
            return logical;
        }
        return fsRoot.resolve(text.substring(1));
    }

    boolean exists(Path logical) {
        return Files.exists(real(logical));
    }

    boolean isRegularFile(Path logical) {
        return Files.isRegularFile(real(logical));
    }

    /** Writes a definition file; {@code mode644} sets rw-r--r-- where POSIX permissions exist. */
    void writeFile(Path logical, byte[] content, boolean mode644) throws ServiceException {
        if (dryRun) {
            dry("would write " + logical + " (" + content.length + " bytes)");
            return;
        }
        Path target = real(logical);
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(target, content);
            if (mode644) {
                try {
                    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r--r--"));
                } catch (UnsupportedOperationException ignored) {
                    // not a POSIX file system
                }
            }
            Log.debug("wrote " + target);
        } catch (IOException | RuntimeException e) {
            throw new ServiceException("Writing " + logical + " failed: " + Log.describe(e)
                    + "\nCheck that you may write to " + logical.getParent() + "."
                    + (os == Platform.OS.WINDOWS ? "" : " For a system service run the command with sudo."));
        }
    }

    /**
     * Writes {@code content} to a new temporary file with a random name (never a
     * predictable one) and returns it; the caller deletes it in a {@code finally}.
     */
    Path writeTempFile(String prefix, String suffix, byte[] content) throws ServiceException {
        if (dryRun) {
            // "RANDOM" stands for the random part; it must be a valid file name on Windows too.
            Path placeholder = tempDir.resolve(prefix + "RANDOM" + suffix);
            dry("would write a temporary file " + placeholder + " (" + content.length + " bytes)");
            return placeholder;
        }
        Path file = null;
        try {
            file = Files.createTempFile(tempDir, prefix, suffix);
            Files.write(file, content);
            return file;
        } catch (IOException | RuntimeException e) {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // best effort
                }
            }
            throw new ServiceException("Writing a temporary file in " + tempDir + " failed: " + Log.describe(e)
                    + "\nCheck that the TEMP folder exists and is writable.");
        }
    }

    void createDirectories(Path logical) throws ServiceException {
        if (dryRun) {
            if (!exists(logical)) {
                dry("would create directory " + logical);
            }
            return;
        }
        try {
            Files.createDirectories(real(logical));
        } catch (IOException | RuntimeException e) {
            throw new ServiceException("Creating directory " + logical + " failed: " + Log.describe(e));
        }
    }

    void deleteFile(Path logical) throws ServiceException {
        if (dryRun) {
            dry("would delete " + logical);
            return;
        }
        try {
            Files.deleteIfExists(real(logical));
            Log.debug("deleted " + real(logical));
        } catch (IOException | RuntimeException e) {
            throw new ServiceException("Deleting " + logical + " failed: " + Log.describe(e)
                    + "\nDelete it by hand, then run the command again.");
        }
    }

    // ------------------------------------------------------------------ commands

    /** Runs a read-only command (also in dry-run mode). */
    CommandRunner.Result query(String... command) {
        return query(List.of(command));
    }

    CommandRunner.Result query(List<String> command) {
        return runNow(command, CommandRunner.DEFAULT_TIMEOUT);
    }

    /** Runs a state-changing command; in dry-run mode prints it and reports success. */
    CommandRunner.Result exec(String... command) {
        return exec(List.of(command));
    }

    CommandRunner.Result exec(List<String> command) {
        if (dryRun) {
            dry("would run: " + display(command));
            return CommandRunner.Result.ok("");
        }
        return runNow(command, CommandRunner.DEFAULT_TIMEOUT);
    }

    /** Runs a read-only PowerShell script. */
    CommandRunner.Result queryPowerShell(String script) {
        return runNow(PowerShell.command(script), CommandRunner.DEFAULT_TIMEOUT);
    }

    /** Runs a state-changing PowerShell script; in dry-run mode prints it instead. */
    CommandRunner.Result execPowerShell(String script) {
        if (dryRun) {
            StringBuilder sb = new StringBuilder("would run PowerShell (-EncodedCommand):");
            for (String line : script.split("\n")) {
                sb.append("\n      ").append(line);
            }
            dry(sb.toString());
            return CommandRunner.Result.ok("");
        }
        return runNow(PowerShell.command(script), Duration.ofSeconds(180));
    }

    /** Throws a complete error message when {@code result} is a failure. */
    static void check(CommandRunner.Result result, String what, List<String> command, String next)
            throws ServiceException {
        if (!result.ok()) {
            throw ServiceException.commandFailed(what, display(command), result, next);
        }
    }

    private CommandRunner.Result runNow(List<String> requested, Duration timeout) {
        List<String> command = resolveProgram(requested);
        Log.debug("running: " + display(command));
        CommandRunner.Result result = runner.run(command, timeout);
        Log.debug("exit " + result.exitCode() + (result.timedOut() ? " (timed out)" : "")
                + (result.output().isBlank() ? "" : ": " + result.output().strip()));
        return result;
    }

    /** Replaces a bare helper-program name with its absolute path where one exists. */
    List<String> resolveProgram(List<String> command) {
        if (command.isEmpty()) {
            return command;
        }
        String program = Programs.resolve(command.get(0), os, name -> env(name), programExists);
        if (program.equals(command.get(0))) {
            return command;
        }
        List<String> resolved = new ArrayList<>(command);
        resolved.set(0, program);
        return resolved;
    }

    /** How a command is shown to the user; PowerShell scripts are shown decoded. */
    static String display(List<String> command) {
        String script = PowerShell.scriptOf(command);
        if (script != null) {
            String body = script.startsWith(PowerShell.PRELUDE) ? script.substring(PowerShell.PRELUDE.length()) : script;
            return "powershell.exe -EncodedCommand <" + body.strip().replace("\n", "; ") + ">";
        }
        return Text.sh(command);
    }

    void sleep(long millis) {
        if (dryRun) {
            return;
        }
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ privileges and identity

    /** Numeric user id on Unix ({@code id -u}). */
    String uid() throws ServiceException {
        if (uid == null) {
            List<String> command = List.of("id", "-u");
            CommandRunner.Result result = query(command);
            check(result, "Finding your user id", command, "Make sure the 'id' command is on the PATH.");
            String text = result.output().strip();
            if (!text.matches("\\d+")) {
                throw new ServiceException("Finding your user id failed: 'id -u' printed '" + text + "'.");
            }
            uid = text;
        }
        return uid;
    }

    /** Unix: running as root. */
    boolean isRoot() throws ServiceException {
        if (elevated != null) {
            return elevated;
        }
        return "0".equals(uid());
    }

    /** Windows: running with an elevated (High or System integrity) token. */
    boolean isWindowsElevated() {
        if (elevated != null) {
            return elevated;
        }
        CommandRunner.Result result = query("whoami", "/groups");
        String text = result.output();
        // Integrity-level SIDs are language independent: High = 12288, System = 16384.
        return result.ok() && (text.contains("S-1-16-12288") || text.contains("S-1-16-16384"));
    }

    /** Windows: {@code DOMAIN\\user} of the current user. */
    String windowsUser() throws ServiceException {
        if (windowsUser == null) {
            windowsUser = lookUpWindowsUser();
        }
        return windowsUser;
    }

    private String lookUpWindowsUser() throws ServiceException {
        List<String> command = List.of("whoami");
        CommandRunner.Result result = query(command);
        String text = result.output().strip();
        if (result.ok() && !text.isEmpty() && !text.contains("\n")) {
            return text;
        }
        String domain = env("USERDOMAIN");
        String user = env("USERNAME");
        if (user != null) {
            return domain == null ? user : domain + "\\" + user;
        }
        check(result, "Finding the current Windows user", command, "");
        throw new ServiceException("Finding the current Windows user failed: 'whoami' printed '" + text + "'.");
    }

    /** systemd is the running init system and {@code systemctl} is available. */
    boolean systemdPresent() {
        if (systemd != null) {
            return systemd;
        }
        return Files.isDirectory(Path.of("/run/systemd/system")) && onPath("systemctl");
    }

    boolean onPath(String program) {
        String path = env("PATH");
        if (path == null) {
            return false;
        }
        for (String dir : path.split(File.pathSeparator)) {
            if (!dir.isBlank() && Files.isExecutable(Path.of(dir, program))) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ messages

    /** How the user starts App Logger: the release launcher, else {@code java -jar}. */
    List<String> launcher() {
        List<String> command = new ArrayList<>();
        if (appHome != null) {
            command.add(appHome.resolve("bin").resolve(os == Platform.OS.WINDOWS ? "applogger.bat" : "applogger")
                    .toString());
        } else if (appJar != null && runsFromJar) {
            command.add(java.toString());
            command.add("-jar");
            command.add(appJar.toString());
        } else {
            command.add("applogger");
        }
        return command;
    }

    /** The command the user typed, ready to paste (POSIX shell), optionally prefixed with sudo. */
    String rerun(boolean sudo) {
        List<String> command = new ArrayList<>();
        if (sudo) {
            command.add("sudo");
        }
        command.addAll(launcher());
        command.addAll(invocation);
        return Text.sh(command);
    }

    /** A short {@code applogger service ...} hint for the given sub-command. */
    String hint(String subcommand, ServiceSpec spec) {
        StringBuilder sb = new StringBuilder();
        if (spec.scope() == Scope.SYSTEM && os != Platform.OS.WINDOWS) {
            sb.append("sudo ");
        }
        sb.append("applogger service ").append(subcommand);
        if (spec.scope() == Scope.SYSTEM) {
            sb.append(" --scope system");
        }
        if (!ServiceNames.isDefault(spec.name())) {
            sb.append(" --name ").append(spec.name());
        }
        return sb.toString();
    }

    void dry(String message) {
        if (dryOut != null) {
            dryOut.println("  " + message);
        }
    }

    /** Fails, or in dry-run mode only reports, an unmet precondition. */
    void require(boolean condition, String message) throws ServiceException {
        if (condition) {
            return;
        }
        if (dryRun) {
            dry("note: " + message.split("\n", 2)[0] + " (a real install would stop here)");
            return;
        }
        throw new ServiceException(message);
    }

    String osName() {
        return switch (os) {
            case LINUX -> "Linux";
            case MACOS -> "macOS";
            case WINDOWS -> "Windows";
            case OTHER -> System.getProperty("os.name", "this operating system");
        };
    }
}
