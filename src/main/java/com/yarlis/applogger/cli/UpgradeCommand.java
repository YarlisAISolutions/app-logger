/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.Version;
import com.yarlis.applogger.util.Platform;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code applogger upgrade} (also {@code update}): finds the newest release and, for an
 * install from a release archive on Linux or macOS, replaces it in place by running the
 * installer that is bundled in the JAR. Everywhere else it prints the exact steps. See
 * docs/SPEC.md section 7.
 *
 * <p>Nothing here runs unless the user types the command: App Logger never checks for
 * updates by itself.
 */
final class UpgradeCommand {

    /** Where releases live; the same default as {@code install.sh} and {@code install.ps1}. */
    static final String DEFAULT_BASE_URL = "https://github.com/YarlisAISolutions/app-logger/releases";
    static final String INSTALLER_RESOURCE = "/com/yarlis/applogger/install/install.sh";

    private static final String RAW = "https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/";
    private static final String VERSION_RE = "[0-9]+\\.[0-9]+\\.[0-9]+(?:[.+-][0-9A-Za-z.+-]*)?";
    private static final Pattern VERSION = Pattern.compile(VERSION_RE);
    private static final Pattern JAR_ASSET = Pattern.compile("applogger-(" + VERSION_RE + ")\\.jar");
    private static final Pattern ARCHIVE_ASSET = Pattern.compile(
            "applogger-(" + VERSION_RE + ")-(?:linux|macos|windows)-(?:x64|arm64)\\.(?:tar\\.gz|zip)");
    /** {@code SHA256SUMS} of a release is a few hundred bytes; refuse anything absurd. */
    private static final int MAX_SUMS_BYTES = 256 * 1024;

    private UpgradeCommand() {
    }

    /** The machine and the outside world, replaceable in tests. */
    static class Machine {
        Platform.OS os = Platform.os();
        String installedVersion = Version.get();
        Path appHome = Platform.appHome();
        Path appJar = Platform.appJar();
        boolean runsFromJar = Platform.runsFromJar();
        Path userHome = Platform.userHome();

        String env(String name) {
            return System.getenv(name);
        }

        /** The text of {@code <base>/latest/download/SHA256SUMS}. */
        String fetchLatestSums(String baseUrl) throws IOException {
            return UpgradeCommand.fetch(baseUrl, "latest/download/SHA256SUMS", installedVersion);
        }

        /** Runs the bundled installer with {@code sh}; its output goes to {@code out}. */
        int runInstaller(List<String> arguments, PrintStream out) throws IOException, InterruptedException {
            return UpgradeCommand.runBundledInstaller(arguments, out);
        }
    }

    static int run(List<String> rawArgs, PrintStream out, PrintStream err) throws Exception {
        return run(rawArgs, out, err, new Machine());
    }

    static int run(List<String> rawArgs, PrintStream out, PrintStream err, Machine machine) throws Exception {
        Args args = Args.parse(rawArgs, Set.of("version", "base-url"), Set.of("check"), Set.of());
        if (!args.positionals().isEmpty()) {
            throw new UsageException("unexpected argument '" + args.positionals().get(0) + "'");
        }
        String wanted = args.value("version");
        if (wanted != null) {
            wanted = wanted.startsWith("v") ? wanted.substring(1) : wanted;
            if (!VERSION.matcher(wanted).matches()) {
                throw new UsageException("'" + args.value("version") + "' is not a version like 0.1.0");
            }
        }
        String base = args.value("base-url");
        if (base == null || base.isBlank()) {
            base = machine.env("APPLOGGER_BASE_URL");
        }
        boolean defaultBase = base == null || base.isBlank();
        base = defaultBase ? DEFAULT_BASE_URL : stripSlash(base.trim());
        if (base.regionMatches(true, 0, "http://", 0, 7)) {
            throw new UsageException("--base-url must be an https URL or a local directory, not plain http");
        }

        String installed = machine.installedVersion;
        String target = wanted;
        if (target == null) {
            String sums;
            try {
                sums = machine.fetchLatestSums(base);
            } catch (IOException e) {
                err.println("applogger: could not find the latest release at " + base + ": " + e.getMessage());
                err.println("Check the network (a proxy needs -Dhttps.proxyHost/-Dhttps.proxyPort in"
                        + " APPLOGGER_JAVA_OPTS), or upgrade with the installer instead:");
                err.println("  " + installerLine(machine, null, defaultBase ? null : base));
                return Main.FAILURE;
            }
            target = latestVersion(sums);
            if (target == null) {
                err.println("applogger: " + base + "/latest/download/SHA256SUMS names no App Logger release.");
                return Main.FAILURE;
            }
            if (compare(target, installed) <= 0) {
                out.println("App Logger " + installed + " is up to date"
                        + (target.equals(installed) ? "." : " (the latest release is " + target + ")."));
                return Main.OK;
            }
        } else if (target.equals(installed)) {
            out.println("App Logger " + installed + " is already installed.");
            return Main.OK;
        }

        Kind kind = kind(machine);
        if (args.flag("check")) {
            out.println("App Logger " + target + " is available (installed: " + installed + ").");
            if (kind == Kind.ARCHIVE_UNIX) {
                out.println("To install it, run: applogger upgrade"
                        + (wanted != null ? " --version " + target : "")
                        + (!defaultBase ? " --base-url " + shQuote(base) : ""));
            } else {
                manualSteps(out, machine, kind, target, base, defaultBase);
            }
            return Main.OK;
        }
        if (kind != Kind.ARCHIVE_UNIX) {
            out.println("App Logger " + target + " is available (installed: " + installed + ").");
            manualSteps(out, machine, kind, target, base, defaultBase);
            return Main.FAILURE;
        }
        return installArchive(out, err, machine, target, base, defaultBase);
    }

    // ------------------------------------------------------------------ in place (Linux, macOS)

    private static int installArchive(PrintStream out, PrintStream err, Machine machine, String target, String base,
            boolean defaultBase) throws IOException, InterruptedException {
        Path home = machine.appHome;
        Path parent = home.getParent();
        if (parent == null || !Files.isWritable(parent) || !Files.isWritable(home)) {
            err.println("applogger: no permission to replace " + home + ".");
            err.println("Run the upgrade as the account that installed it"
                    + " (for a system-wide install: sudo applogger upgrade).");
            return Main.FAILURE;
        }
        List<String> arguments = new ArrayList<>(List.of("--dir", home.toString(), "--version", target,
                "--no-path-update", "--quiet"));
        Path linkDir = commandLinkDir(machine);
        if (linkDir != null) {
            arguments.add("--bin-dir");
            arguments.add(linkDir.toString());
        } else {
            arguments.add("--no-bin-link");
        }
        if (!defaultBase) {
            arguments.add("--base-url");
            arguments.add(base);
        }
        String from = machine.installedVersion;
        boolean hasConfig = Files.isRegularFile(home.resolve("conf").resolve("applogger.conf"));
        out.println("Upgrading App Logger " + from + " to " + target + " in " + home + " ...");
        int code = machine.runInstaller(arguments, out);
        // From here on this process runs from files the installer has replaced: keep it short.
        if (code != 0) {
            err.println("applogger: the upgrade failed (installer exit code " + code + "); App Logger " + from
                    + " is still installed.");
            return Main.FAILURE;
        }
        out.println("App Logger " + target + " is installed."
                + (hasConfig ? " Your conf/applogger.conf was kept." : ""));
        out.println("If App Logger runs as a service, restart it to use the new version:");
        out.println("  applogger restart");
        return Main.OK;
    }

    /**
     * The directory of the {@code applogger} command link that points at this install, so
     * the installer refreshes that link instead of creating a second one. {@code null}
     * when there is none (the installer is then told not to touch any command link).
     */
    static Path commandLinkDir(Machine machine) {
        Path launcher = machine.appHome.resolve("bin").resolve("applogger");
        Set<Path> candidates = new LinkedHashSet<>();
        String path = machine.env("PATH");
        if (path != null) {
            for (String entry : path.split(java.io.File.pathSeparator)) {
                if (!entry.isBlank()) {
                    try {
                        candidates.add(Path.of(entry).toAbsolutePath().normalize());
                    } catch (RuntimeException ignored) {
                        // not a usable path entry
                    }
                }
            }
        }
        String binDirEnv = machine.env("APPLOGGER_BIN_DIR");
        if (binDirEnv != null && !binDirEnv.isBlank()) {
            try {
                candidates.add(Path.of(binDirEnv).toAbsolutePath().normalize());
            } catch (RuntimeException ignored) {
                // not a usable path entry
            }
        }
        candidates.add(machine.userHome.resolve(".local").resolve("bin"));
        candidates.add(Path.of("/usr/local/bin"));
        for (Path dir : candidates) {
            Path link = dir.resolve("applogger");
            try {
                if (dir.isAbsolute() && Files.isSymbolicLink(link) && Files.isSameFile(link, launcher)) {
                    return dir;
                }
            } catch (IOException | RuntimeException ignored) {
                // a dangling link or an unreadable directory: not ours
            }
        }
        return null;
    }

    private static int runBundledInstaller(List<String> arguments, PrintStream out)
            throws IOException, InterruptedException {
        Path script = Files.createTempFile("applogger-install", ".sh");
        try {
            try (InputStream in = UpgradeCommand.class.getResourceAsStream(INSTALLER_RESOURCE)) {
                if (in == null) {
                    throw new IOException("this build does not include the installer");
                }
                // LF only, whatever the checkout that built the JAR used.
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
                Files.writeString(script, text, StandardCharsets.UTF_8);
            }
            List<String> command = new ArrayList<>();
            command.add("sh");
            command.add(script.toString());
            command.addAll(arguments);
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
            // The arguments above decide these; a stale variable must not.
            builder.environment().remove("APPLOGGER_VERSION");
            builder.environment().remove("APPLOGGER_INSTALL_DIR");
            builder.environment().remove("APPLOGGER_BIN_DIR");
            Process process = builder.start();
            process.getOutputStream().close();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.println(line);
                }
            }
            return process.waitFor();
        } finally {
            try {
                Files.deleteIfExists(script);
            } catch (IOException ignored) {
                // a leftover temporary file is harmless
            }
        }
    }

    // ------------------------------------------------------------------ everything else: the steps

    enum Kind { ARCHIVE_UNIX, ARCHIVE_WINDOWS, PLAIN_JAR, SOURCE }

    static Kind kind(Machine machine) {
        if (machine.appHome != null) {
            if (machine.os == Platform.OS.WINDOWS) {
                return Kind.ARCHIVE_WINDOWS;
            }
            // Anything else with a release layout has a POSIX shell; the installer itself
            // refuses systems it has no build for.
            return Kind.ARCHIVE_UNIX;
        }
        return machine.runsFromJar ? Kind.PLAIN_JAR : Kind.SOURCE;
    }

    private static void manualSteps(PrintStream out, Machine machine, Kind kind, String target, String base,
            boolean defaultBase) {
        switch (kind) {
            case ARCHIVE_WINDOWS:
                out.println("On Windows a running program cannot replace its own files, so upgrade in three steps:");
                out.println("  1. If App Logger runs as a service, stop it:   applogger stop");
                out.println("  2. In PowerShell (elevated for a system-wide install):");
                out.println("       " + installerLine(machine, target, defaultBase ? null : base));
                out.println("  3. Start the service again:                     applogger start");
                break;
            case PLAIN_JAR:
                out.println("This App Logger runs from a plain JAR (" + machine.appJar + "). To upgrade:");
                out.println("  1. Download " + base + "/download/v" + target + "/applogger-" + target + ".jar");
                out.println("     and check it against SHA256SUMS from the same place.");
                out.println("  2. Replace " + machine.appJar + " with it"
                        + " (on Windows stop App Logger first), then restart App Logger.");
                out.println("Or switch to the archive with its own Java runtime:");
                out.println("  " + installerLine(machine, null, defaultBase ? null : base));
                break;
            default:
                out.println("This App Logger runs from compiled classes, not from a release."
                        + " Update the source tree and build again (java build/Build.java).");
                break;
        }
    }

    /** The one-line installer for this OS, pointed at this install when there is one. */
    static String installerLine(Machine machine, String version, String base) {
        if (machine.os == Platform.OS.WINDOWS) {
            StringBuilder sb = new StringBuilder("& ([scriptblock]::Create((irm " + RAW + "install.ps1)))");
            if (machine.appHome != null) {
                sb.append(" -InstallDir '").append(machine.appHome.toString().replace("'", "''")).append('\'');
            }
            if (version != null) {
                sb.append(" -Version ").append(version);
            }
            if (base != null) {
                sb.append(" -BaseUrl '").append(base.replace("'", "''")).append('\'');
            }
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder("curl -fsSL " + RAW + "install.sh | sh");
        List<String> options = new ArrayList<>();
        if (machine.appHome != null) {
            options.add("--dir " + shQuote(machine.appHome.toString()));
        }
        if (version != null) {
            options.add("--version " + version);
        }
        if (base != null) {
            options.add("--base-url " + shQuote(base));
        }
        if (!options.isEmpty()) {
            sb.append(" -s -- ").append(String.join(" ", options));
        }
        return sb.toString();
    }

    private static String shQuote(String value) {
        return value.matches("[A-Za-z0-9_./:@%+=,-]+") ? value : "'" + value.replace("'", "'\\''") + "'";
    }

    // ------------------------------------------------------------------ versions

    /** The newest version named by a release's {@code SHA256SUMS}, or {@code null}. */
    static String latestVersion(String sums) {
        String best = null;
        for (String line : sums.split("\\R")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 2) {
                continue;
            }
            String name = parts[1].startsWith("*") ? parts[1].substring(1) : parts[1];
            Matcher m = JAR_ASSET.matcher(name);
            if (!m.matches()) {
                m = ARCHIVE_ASSET.matcher(name);
            }
            if (m.matches() && (best == null || compare(m.group(1), best) > 0)) {
                best = m.group(1);
            }
        }
        return best;
    }

    /**
     * Orders versions: numbers first, then a version without a suffix after the same
     * numbers with one ({@code 1.0.0-rc1 < 1.0.0}). Anything unreadable sorts first.
     */
    static int compare(String a, String b) {
        long[] x = numbers(a);
        long[] y = numbers(b);
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) {
                return Long.compare(x[i], y[i]);
            }
        }
        String sa = suffix(a);
        String sb = suffix(b);
        if (sa.isEmpty() || sb.isEmpty()) {
            return Boolean.compare(sa.isEmpty(), sb.isEmpty());
        }
        return sa.compareTo(sb);
    }

    private static final Pattern NUMBERS = Pattern.compile("^([0-9]{1,9})\\.([0-9]{1,9})\\.([0-9]{1,9})(.*)$");

    private static long[] numbers(String version) {
        Matcher m = NUMBERS.matcher(version == null ? "" : version);
        if (!m.matches()) {
            return new long[] {-1, -1, -1};
        }
        return new long[] {Long.parseLong(m.group(1)), Long.parseLong(m.group(2)), Long.parseLong(m.group(3))};
    }

    private static String suffix(String version) {
        Matcher m = NUMBERS.matcher(version == null ? "" : version);
        return m.matches() ? m.group(4) : "";
    }

    // ------------------------------------------------------------------ download

    /** Reads {@code <base>/<path>}: {@code base} is an https URL, a {@code file://} URL or a directory. */
    static String fetch(String base, String path, String version) throws IOException {
        if (base.regionMatches(true, 0, "https://", 0, 8)) {
            HttpURLConnection connection;
            try {
                connection = (HttpURLConnection) URI.create(base + "/" + path).toURL().openConnection();
            } catch (IllegalArgumentException e) {
                throw new IOException("invalid URL: " + e.getMessage(), e);
            }
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(20_000);
            connection.setRequestProperty("User-Agent", "applogger/" + version);
            connection.setRequestProperty("Accept", "*/*");
            try {
                int status = connection.getResponseCode();
                if (status != 200) {
                    throw new IOException("HTTP " + status);
                }
                try (InputStream in = connection.getInputStream()) {
                    return readCapped(in);
                }
            } finally {
                connection.disconnect();
            }
        }
        Path directory = resolveLocalBase(base);
        Path file = directory.resolve(path);
        if (!Files.isRegularFile(file)) {
            throw new IOException(file + " not found");
        }
        try (InputStream in = Files.newInputStream(file)) {
            return readCapped(in);
        }
    }

    private static Path resolveLocalBase(String base) throws IOException {
        try {
            if (base.regionMatches(true, 0, "file://", 0, 7)) {
                URI uri = URI.create(base);
                if ("localhost".equalsIgnoreCase(uri.getAuthority())
                        && uri.getRawQuery() == null && uri.getRawFragment() == null) {
                    String rawPath = uri.getRawPath();
                    if (rawPath == null || rawPath.isEmpty()) {
                        throw new IOException("invalid file URL: " + base);
                    }
                    uri = URI.create("file://" + rawPath);
                }
                return Path.of(uri);
            }
            return Path.of(base);
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid mirror path: " + e.getMessage(), e);
        }
    }

    private static String readCapped(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_SUMS_BYTES + 1);
        if (bytes.length > MAX_SUMS_BYTES) {
            throw new IOException("the response is larger than " + MAX_SUMS_BYTES + " bytes");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String stripSlash(String value) {
        String v = value;
        while (v.length() > 1 && v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }
}
