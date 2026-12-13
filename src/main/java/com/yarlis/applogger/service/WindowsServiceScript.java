/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import java.util.ArrayList;
import java.util.List;

/**
 * PowerShell scripts that manage App Logger as a native Windows service (Service
 * Control Manager). Pure: they only produce text, run through {@link PowerShell}.
 */
public final class WindowsServiceScript {

    private WindowsServiceScript() {
    }

    /** {@code sc.exe} by absolute path, so a planted {@code sc.exe} in the current folder is never run. */
    static final String SC = "& \"$env:SystemRoot\\System32\\sc.exe\"";

    /**
     * The service's binary path:
     * {@code "<java.exe>" --enable-native-access=ALL-UNNAMED <jvmArgs> -Xrs -jar "<jar>"
     * service run-native --name <svc> --config "<cfg>" --log-file "<log>"}. {@code -Xrs}
     * keeps a JVM in session 0 alive when an interactive user logs off.
     */
    public static String binaryPath(ServiceSpec spec) {
        List<String> args = new ArrayList<>();
        args.add(Text.win(Text.windowsPath(spec.java()), true));
        args.add("--enable-native-access=ALL-UNNAMED");
        for (String jvmArg : spec.jvmArgs()) {
            args.add(Text.win(jvmArg, false));
        }
        args.add("-Xrs");
        args.add("-jar");
        args.add(Text.win(Text.windowsPath(spec.appJar()), true));
        args.add("service");
        args.add("run-native");
        args.add("--name");
        args.add(ServiceNames.windowsService(spec.name()));
        args.add("--config");
        args.add(Text.win(Text.windowsPath(spec.configFile()), true));
        if (spec.logFile() != null) {
            args.add("--log-file");
            args.add(Text.win(Text.windowsPath(spec.logFile()), true));
        }
        return Text.joinWin(args);
    }

    /**
     * Install (or replace) the service, configure restart-on-crash and start it. An
     * on-demand service gets startup type Manual and is not started.
     */
    public static String render(ServiceSpec spec) {
        String name = PowerShell.quote(ServiceNames.windowsService(spec.name()));
        StringBuilder sb = new StringBuilder(PowerShell.PRELUDE);
        sb.append("$name = ").append(name).append('\n');
        sb.append(removeExisting());
        sb.append("New-Service -Name $name")
                .append(" -BinaryPathName ").append(PowerShell.quote(binaryPath(spec)))
                .append(" -DisplayName ").append(PowerShell.quote(ServiceNames.windowsDisplayName(spec.name())))
                .append(" -Description ").append(PowerShell.quote(spec.description()))
                .append(" -StartupType ").append(onDemand(spec) ? "Manual" : "Automatic").append(" | Out-Null\n");
        sb.append("$failure = ").append(SC)
                .append(" failure $name reset= 86400 actions= restart/5000/restart/5000/restart/60000\n");
        sb.append("if ($LASTEXITCODE -ne 0) { throw \"sc.exe failure exited with code ${LASTEXITCODE}: $failure\" }\n");
        // Also restart after a failed start (e.g. the port is still busy at boot), not only after a crash.
        sb.append("$flag = ").append(SC).append(" failureflag $name 1\n");
        sb.append("if ($LASTEXITCODE -ne 0) { throw \"sc.exe failureflag exited with code ${LASTEXITCODE}: $flag\" }\n");
        if (onDemand(spec)) {
            sb.append("Write-Output \"Service $name installed (manual start).\"\n");
            return sb.toString();
        }
        sb.append("Start-Service -Name $name\n");
        sb.append("Write-Output \"Service $name installed and started.\"\n");
        return sb.toString();
    }

    private static boolean onDemand(ServiceSpec spec) {
        return spec.startMode() == StartMode.ON_DEMAND;
    }

    /** Stop and delete the service. */
    public static String uninstall(String serviceName) {
        return PowerShell.PRELUDE + "$name = " + PowerShell.quote(serviceName) + "\n" + removeExisting();
    }

    /** Prints {@code Running}, {@code Stopped}, ... or nothing when the service does not exist. */
    public static String status(String serviceName) {
        return PowerShell.PRELUDE + "(Get-Service -Name " + PowerShell.quote(serviceName)
                + " -ErrorAction SilentlyContinue).Status\n";
    }

    public static String start(String serviceName) {
        return PowerShell.PRELUDE + "Start-Service -Name " + PowerShell.quote(serviceName) + "\n";
    }

    public static String stop(String serviceName) {
        return PowerShell.PRELUDE + "Stop-Service -Name " + PowerShell.quote(serviceName) + " -Force\n";
    }

    public static String restart(String serviceName) {
        return PowerShell.PRELUDE + "Restart-Service -Name " + PowerShell.quote(serviceName) + " -Force\n";
    }

    private static String removeExisting() {
        return "if (Get-Service -Name $name -ErrorAction SilentlyContinue) {\n"
                + "    Stop-Service -Name $name -Force -ErrorAction SilentlyContinue\n"
                + "    $deleted = " + SC + " delete $name\n"
                + "    if ($LASTEXITCODE -ne 0) { throw \"sc.exe delete exited with code ${LASTEXITCODE}: $deleted\" }\n"
                + "    $deadline = (Get-Date).AddSeconds(30)\n"
                + "    while ((Get-Service -Name $name -ErrorAction SilentlyContinue) -and ((Get-Date) -lt $deadline)) {\n"
                + "        Start-Sleep -Milliseconds 250\n"
                + "    }\n"
                + "    if (Get-Service -Name $name -ErrorAction SilentlyContinue) {\n"
                + "        throw \"Service $name is marked for deletion but still exists. Close services.msc,"
                + " Event Viewer and other tools that have it open, then try again.\"\n"
                + "    }\n"
                + "}\n";
    }
}
