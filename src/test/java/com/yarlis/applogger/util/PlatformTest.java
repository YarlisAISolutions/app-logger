/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class PlatformTest {

    @Test
    public void detectsOperatingSystemFamilies() {
        Assert.eq(Platform.OS.WINDOWS, Platform.detect("Windows 11"));
        Assert.eq(Platform.OS.WINDOWS, Platform.detect("Windows Server 2025"));
        Assert.eq(Platform.OS.MACOS, Platform.detect("Mac OS X"));
        Assert.eq(Platform.OS.MACOS, Platform.detect("Darwin"));
        Assert.eq(Platform.OS.LINUX, Platform.detect("Linux"));
        Assert.eq(Platform.OS.OTHER, Platform.detect("FreeBSD"));
        Assert.eq(Platform.OS.OTHER, Platform.detect("AIX"));
        Assert.eq(Platform.OS.OTHER, Platform.detect(null));
    }

    @Test
    public void normalisesArchitectures() {
        Assert.eq("x64", Platform.normalizeArch("amd64"));
        Assert.eq("x64", Platform.normalizeArch("x86_64"));
        Assert.eq("arm64", Platform.normalizeArch("aarch64"));
        Assert.eq("arm64", Platform.normalizeArch("ARM64"));
        Assert.eq("riscv64", Platform.normalizeArch("riscv64"));
        Assert.eq("unknown", Platform.normalizeArch(""));
    }

    @Test
    public void javaExecutableExists() {
        Path java = Platform.javaExecutable();
        Assert.isTrue(java.isAbsolute(), "java path must be absolute: " + java);
        Assert.isTrue(Files.isRegularFile(java), "java launcher must exist: " + java);
        Assert.isTrue(Files.isRegularFile(Platform.javawExecutable()), "javaw/java must exist");
    }

    @Test
    public void appLocationIsKnown() {
        Path location = Platform.appJar();
        Assert.notNull(location, "application location");
        Assert.isTrue(Files.exists(location), "application location must exist: " + location);
    }

    @Test
    public void linuxDirectoriesHonourXdg() {
        Assume.that(!Platform.isWindows(), "POSIX path layout");
        Path home = Path.of("/home/siri");
        Platform.Dirs plain = Platform.dirs(Platform.OS.LINUX, name -> null, home);
        Assert.eq(Path.of("/home/siri/.config/applogger"), plain.userConfig());
        Assert.eq(Path.of("/etc/applogger"), plain.systemConfig());
        Assert.eq(Path.of("/home/siri/.local/state/applogger"), plain.userLogs());
        Assert.eq(Path.of("/var/log/applogger"), plain.systemLogs());

        Map<String, String> env = Map.of("XDG_CONFIG_HOME", "/cfg", "XDG_STATE_HOME", "relative/ignored");
        Platform.Dirs xdg = Platform.dirs(Platform.OS.LINUX, env::get, home);
        Assert.eq(Path.of("/cfg/applogger"), xdg.userConfig());
        Assert.eq(Path.of("/home/siri/.local/state/applogger"), xdg.userLogs());
    }

    @Test
    public void macDirectoriesFollowLibraryLayout() {
        Assume.that(!Platform.isWindows(), "POSIX path layout");
        Platform.Dirs dirs = Platform.dirs(Platform.OS.MACOS, name -> null, Path.of("/Users/siri"));
        Assert.eq(Path.of("/Users/siri/Library/Application Support/AppLogger"), dirs.userConfig());
        Assert.eq(Path.of("/Library/Application Support/AppLogger"), dirs.systemConfig());
        Assert.eq(Path.of("/Users/siri/Library/Logs/AppLogger"), dirs.userLogs());
        Assert.eq(Path.of("/Library/Logs/AppLogger"), dirs.systemLogs());
    }

    @Test
    public void windowsDirectoriesUseKnownFolders() {
        Assume.that(Platform.isWindows(), "Windows path layout");
        Map<String, String> env = Map.of(
                "APPDATA", "C:\\Users\\siri\\AppData\\Roaming",
                "LOCALAPPDATA", "C:\\Users\\siri\\AppData\\Local",
                "ProgramData", "C:\\ProgramData");
        Platform.Dirs dirs = Platform.dirs(Platform.OS.WINDOWS, env::get, Path.of("C:\\Users\\siri"));
        Assert.eq(Path.of("C:\\Users\\siri\\AppData\\Roaming\\AppLogger"), dirs.userConfig());
        Assert.eq(Path.of("C:\\ProgramData\\AppLogger"), dirs.systemConfig());
        Assert.eq(Path.of("C:\\Users\\siri\\AppData\\Local\\AppLogger\\logs"), dirs.userLogs());
        Assert.eq(Path.of("C:\\ProgramData\\AppLogger\\logs"), dirs.systemLogs());
    }

    @Test
    public void currentDirectoriesAreAbsolute() {
        Platform.Dirs dirs = Platform.dirs();
        Assert.isTrue(dirs.userConfig().isAbsolute(), "userConfig absolute");
        Assert.isTrue(dirs.systemConfig().isAbsolute(), "systemConfig absolute");
        Assert.isTrue(dirs.userLogs().isAbsolute(), "userLogs absolute");
        Assert.isTrue(dirs.systemLogs().isAbsolute(), "systemLogs absolute");
    }
}
