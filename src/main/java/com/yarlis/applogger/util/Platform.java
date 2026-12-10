/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Everything App Logger needs to know about the machine it runs on: operating
 * system, CPU architecture, where the JVM and the application live, and the
 * conventional per-OS directories for configuration and logs.
 */
public final class Platform {

    /** Operating-system family. */
    public enum OS { WINDOWS, MACOS, LINUX, OTHER }

    /** Conventional directories, all absolute. */
    public record Dirs(Path userConfig, Path systemConfig, Path userLogs, Path systemLogs) {
    }

    private static final OS CURRENT = detect(System.getProperty("os.name", ""));

    private Platform() {
    }

    // ------------------------------------------------------------------ OS + arch

    public static OS os() {
        return CURRENT;
    }

    public static boolean isWindows() {
        return CURRENT == OS.WINDOWS;
    }

    public static boolean isMac() {
        return CURRENT == OS.MACOS;
    }

    public static boolean isLinux() {
        return CURRENT == OS.LINUX;
    }

    /** Maps a {@code os.name} value to a family. */
    public static OS detect(String osName) {
        String name = osName == null ? "" : osName.trim().toLowerCase(Locale.ROOT);
        // "Darwin" contains "win": test for macOS first and match Windows by prefix.
        if (name.startsWith("mac") || name.contains("darwin")) {
            return OS.MACOS;
        }
        if (name.startsWith("windows")) {
            return OS.WINDOWS;
        }
        if (name.contains("linux")) {
            return OS.LINUX;
        }
        return OS.OTHER;
    }

    /** Normalised CPU architecture: {@code x64}, {@code arm64}, or the raw lower-cased {@code os.arch}. */
    public static String arch() {
        return normalizeArch(System.getProperty("os.arch", ""));
    }

    /** Maps an {@code os.arch} value to {@code x64} / {@code arm64} where possible. */
    public static String normalizeArch(String osArch) {
        String arch = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);
        return switch (arch) {
            case "amd64", "x86_64", "x64" -> "x64";
            case "aarch64", "arm64" -> "arm64";
            default -> arch.isEmpty() ? "unknown" : arch;
        };
    }

    /** OS id used in archive names: {@code linux}, {@code macos}, {@code windows}, or {@code other}. */
    public static String osId() {
        return switch (CURRENT) {
            case WINDOWS -> "windows";
            case MACOS -> "macos";
            case LINUX -> "linux";
            case OTHER -> "other";
        };
    }

    /** Human-readable description, e.g. {@code Linux 6.8 (x64)}. */
    public static String describe() {
        return System.getProperty("os.name", "?") + " " + System.getProperty("os.version", "?")
                + " (" + arch() + ")";
    }

    /** Feature version of the running JVM, e.g. 17, 21, 25. */
    public static int javaFeatureVersion() {
        return Runtime.version().feature();
    }

    // ------------------------------------------------------------------ JVM + application location

    /** Absolute path of the {@code java} launcher of the running JVM. */
    public static Path javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java")
                .toAbsolutePath().normalize();
    }

    /**
     * On Windows, {@code javaw.exe} next to {@link #javaExecutable()} when it exists
     * (no console window); otherwise the same as {@link #javaExecutable()}.
     */
    public static Path javawExecutable() {
        if (isWindows()) {
            Path javaw = javaExecutable().resolveSibling("javaw.exe");
            if (Files.isRegularFile(javaw)) {
                return javaw;
            }
        }
        return javaExecutable();
    }

    /**
     * Where the application code was loaded from: the JAR file in normal use, or a
     * classes directory during development. {@code null} if it cannot be determined.
     */
    public static Path appJar() {
        try {
            CodeSource source = Platform.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            return Path.of(source.getLocation().toURI()).toAbsolutePath().normalize();
        } catch (URISyntaxException | RuntimeException e) {
            return null;
        }
    }

    /** True when the application runs from a {@code .jar} file (required for service installs). */
    public static boolean runsFromJar() {
        Path jar = appJar();
        return jar != null && Files.isRegularFile(jar)
                && jar.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    /**
     * Root of the release archive when running from one ({@code <home>/lib/applogger.jar}),
     * otherwise {@code null}.
     */
    public static Path appHome() {
        Path jar = appJar();
        if (jar == null || !Files.isRegularFile(jar)) {
            return null;
        }
        Path lib = jar.getParent();
        if (lib == null || lib.getFileName() == null || !"lib".equals(lib.getFileName().toString())) {
            return null;
        }
        Path home = lib.getParent();
        if (home != null && Files.isDirectory(home.resolve("bin"))) {
            return home;
        }
        return null;
    }

    /** JVM flags used by the launchers and installed services: small, predictable footprint. */
    public static List<String> defaultJvmArgs() {
        return List.of("-XX:+UseSerialGC", "-Xms16m", "-Xmx256m", "-Dfile.encoding=UTF-8");
    }

    public static Path userHome() {
        return Path.of(System.getProperty("user.home", ".")).toAbsolutePath().normalize();
    }

    // ------------------------------------------------------------------ conventional directories

    /** Directories for the current OS, environment and user. */
    public static Dirs dirs() {
        return dirs(CURRENT, System::getenv, userHome());
    }

    /**
     * Pure function behind {@link #dirs()} so every OS layout can be unit-tested anywhere.
     *
     * @param os   operating-system family
     * @param env  environment lookup (may return {@code null})
     * @param home the user's home directory
     */
    public static Dirs dirs(OS os, Function<String, String> env, Path home) {
        switch (os) {
            case WINDOWS: {
                Path roaming = envPath(env, "APPDATA", home.resolve("AppData").resolve("Roaming"));
                Path local = envPath(env, "LOCALAPPDATA", home.resolve("AppData").resolve("Local"));
                Path programData = envPath(env, "ProgramData", Path.of("C:\\ProgramData"));
                return new Dirs(
                        roaming.resolve("AppLogger"),
                        programData.resolve("AppLogger"),
                        local.resolve("AppLogger").resolve("logs"),
                        programData.resolve("AppLogger").resolve("logs"));
            }
            case MACOS:
                return new Dirs(
                        home.resolve("Library").resolve("Application Support").resolve("AppLogger"),
                        Path.of("/Library/Application Support/AppLogger"),
                        home.resolve("Library").resolve("Logs").resolve("AppLogger"),
                        Path.of("/Library/Logs/AppLogger"));
            case LINUX:
            case OTHER:
            default: {
                Path config = envPath(env, "XDG_CONFIG_HOME", home.resolve(".config"));
                Path state = envPath(env, "XDG_STATE_HOME", home.resolve(".local").resolve("state"));
                return new Dirs(
                        config.resolve("applogger"),
                        Path.of("/etc/applogger"),
                        state.resolve("applogger"),
                        Path.of("/var/log/applogger"));
            }
        }
    }

    private static Path envPath(Function<String, String> env, String name, Path fallback) {
        String value = env == null ? null : env.apply(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            Path path = Path.of(value.trim());
            // XDG says relative values must be ignored; the same is sensible everywhere.
            return path.isAbsolute() ? path : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
