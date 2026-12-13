/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.util.RunWindow;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Everything needed to define App Logger as a background service. Pure data: the
 * renderers turn it into a systemd unit, a launchd plist, a Task Scheduler XML or a
 * PowerShell script without touching the machine.
 *
 * @param name        validated service name ({@link ServiceNames#validate})
 * @param scope       user or system
 * @param java        {@code java} launcher
 * @param javaw       {@code javaw.exe} on Windows (no console window), otherwise same as {@code java}
 * @param jvmArgs     JVM flags placed before {@code -jar}
 * @param appJar      the application JAR
 * @param configFile  absolute config file ({@code null} for commands that do not render a definition)
 * @param logFile     where the service's own log ends up: passed as {@code --log-file} on
 *                    Windows, used as {@code StandardOutPath}/{@code StandardErrorPath} by
 *                    launchd; {@code null} for systemd (the journal)
 * @param workingDir  working directory of the service process
 * @param description one-line human description
 * @param runAsUser   Unix system scope: account the service runs as ({@code null} = root)
 * @param runAsGroup  Unix system scope: its group ({@code null} = the account's primary group)
 * @param startMode   when the service runs ({@code null} = {@link StartMode#ALWAYS})
 * @param window      the run window of a {@link StartMode#SCHEDULED} service, otherwise {@code null}
 */
public record ServiceSpec(String name, Scope scope, Path java, Path javaw, List<String> jvmArgs,
                          Path appJar, Path configFile, Path logFile, Path workingDir,
                          String description, String runAsUser, String runAsGroup,
                          StartMode startMode, RunWindow window) {

    /** Description used for the default service name. */
    public static final String DESCRIPTION = "App Logger - tails application logs and serves them over HTTP";

    public ServiceSpec {
        jvmArgs = jvmArgs == null ? List.of() : List.copyOf(jvmArgs);
        description = description == null || description.isBlank() ? DESCRIPTION : description;
        startMode = startMode == null ? StartMode.ALWAYS : startMode;
        if ((startMode == StartMode.SCHEDULED) != (window != null)) {
            throw new IllegalArgumentException("a run window goes with start mode scheduled, and only with it");
        }
    }

    /** A spec that is always running (starts at boot or login). */
    public ServiceSpec(String name, Scope scope, Path java, Path javaw, List<String> jvmArgs,
                       Path appJar, Path configFile, Path logFile, Path workingDir,
                       String description, String runAsUser, String runAsGroup) {
        this(name, scope, java, javaw, jvmArgs, appJar, configFile, logFile, workingDir, description,
                runAsUser, runAsGroup, StartMode.ALWAYS, null);
    }

    /** The same spec with another start mode; {@code newWindow} only for {@link StartMode#SCHEDULED}. */
    public ServiceSpec withStart(StartMode mode, RunWindow newWindow) {
        return new ServiceSpec(name, scope, java, javaw, jvmArgs, appJar, configFile, logFile, workingDir,
                description, runAsUser, runAsGroup, mode, newWindow);
    }

    /** A spec that runs as the default account (root / LocalSystem / the current user). */
    public ServiceSpec(String name, Scope scope, Path java, Path javaw, List<String> jvmArgs,
                       Path appJar, Path configFile, Path logFile, Path workingDir, String description) {
        this(name, scope, java, javaw, jvmArgs, appJar, configFile, logFile, workingDir, description, null, null);
    }

    /** The same spec with other java, JAR and config paths (the real paths after the trust check). */
    public ServiceSpec withPaths(Path newJava, Path newJar, Path newConfig) {
        Path newWorkingDir = newConfig != null && newConfig.getParent() != null ? newConfig.getParent() : workingDir;
        return new ServiceSpec(name, scope, newJava, java.equals(javaw) ? newJava : javaw, jvmArgs, newJar,
                newConfig, logFile, newWorkingDir, description, runAsUser, runAsGroup, startMode, window);
    }

    /** The same spec with extra JVM arguments appended. */
    public ServiceSpec withExtraJvmArgs(List<String> extra) {
        List<String> all = new ArrayList<>(jvmArgs);
        all.addAll(extra);
        return new ServiceSpec(name, scope, java, javaw, all, appJar, configFile, logFile, workingDir,
                description, runAsUser, runAsGroup, startMode, window);
    }

    /** {@link #DESCRIPTION}, suffixed with the name when it is not the default. */
    public static String describeName(String name) {
        return ServiceNames.isDefault(name) ? DESCRIPTION : DESCRIPTION + " (" + name + ")";
    }

    /**
     * Arguments after {@code -jar <appJar>}:
     * {@code run --config <cfg> [--log-file <log>] [--window <HH:MM-HH:MM> --days <days>]}.
     *
     * @param spell       how paths are written for the target OS
     * @param withLogFile whether to add {@code --log-file} (when {@link #logFile()} is set)
     */
    public List<String> runArguments(Function<Path, String> spell, boolean withLogFile) {
        List<String> args = new ArrayList<>();
        args.add("run");
        args.add("--config");
        args.add(spell.apply(configFile));
        if (withLogFile && logFile != null) {
            args.add("--log-file");
            args.add(spell.apply(logFile));
        }
        args.addAll(windowArguments());
        return args;
    }

    /** {@code --window <HH:MM-HH:MM> --days <days>} for a scheduled service, otherwise nothing. */
    public List<String> windowArguments() {
        if (window == null) {
            return List.of();
        }
        return List.of("--window", window.window(), "--days", window.daysText());
    }

    /**
     * The complete service command line as separate arguments:
     * {@code <java> <jvmArgs> -jar <appJar> run --config <cfg> [--log-file <log>]}.
     */
    public List<String> commandLine(Function<Path, String> spell, boolean withLogFile) {
        List<String> args = new ArrayList<>();
        args.add(spell.apply(java));
        args.addAll(jvmArgs);
        args.add("-jar");
        args.add(spell.apply(appJar));
        args.addAll(runArguments(spell, withLogFile));
        return args;
    }

    /**
     * Rejects values no service definition format can carry: control characters
     * (line breaks would end a systemd directive, XML 1.0 cannot contain most of them).
     */
    public void validateForDefinition() throws ServiceException {
        List<String> values = new ArrayList<>();
        values.add(String.valueOf(java));
        values.add(String.valueOf(javaw));
        values.addAll(jvmArgs);
        values.add(String.valueOf(appJar));
        values.add(String.valueOf(configFile));
        values.add(String.valueOf(logFile));
        values.add(String.valueOf(workingDir));
        values.add(description);
        for (String value : values) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw ServiceException.usage("Cannot define a service for '" + value.replaceAll("\\p{Cntrl}", "?")
                            + "': it contains a control character (such as a line break)."
                            + " Rename or move the file so its path has none.");
                }
            }
        }
    }
}
