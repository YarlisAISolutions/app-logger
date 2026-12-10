/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

public class ConfigLocatorTest {

    private final Path root = Temp.dir();
    private final Path cwd = root.resolve("cwd");
    private final Platform.Dirs dirs = new Platform.Dirs(root.resolve("user"), root.resolve("system"),
            root.resolve("ulogs"), root.resolve("slogs"));
    private final Path appHome = root.resolve("home");

    private Optional<Path> find(String explicit, Map<String, String> env) {
        return ConfigLocator.find(explicit, env::get, cwd, dirs, appHome);
    }

    @Test
    public void followsTheLookupOrder() {
        Map<String, String> none = Map.of();
        Assert.isTrue(find(null, none).isEmpty(), "nothing exists yet");

        Path app = Temp.file(appHome.resolve("conf"), "applogger.conf", "x");
        Assert.eq(app, find(null, none).orElseThrow());
        Path system = Temp.file(dirs.systemConfig(), "applogger.conf", "x");
        Assert.eq(system, find(null, none).orElseThrow());
        Path user = Temp.file(dirs.userConfig(), "applogger.conf", "x");
        Assert.eq(user, find(null, none).orElseThrow());
        Path local = Temp.file(cwd, "applogger.conf", "x");
        Assert.eq(local, find(null, none).orElseThrow());

        Path fromEnv = Temp.file(root, "env.conf", "x");
        Assert.eq(fromEnv, find(null, Map.of("APPLOGGER_CONFIG", fromEnv.toString())).orElseThrow());
        Path explicit = Temp.file(root, "explicit.conf", "x");
        Assert.eq(explicit, find(explicit.toString(), Map.of("APPLOGGER_CONFIG", fromEnv.toString())).orElseThrow());
    }

    @Test
    public void explicitChoicesAreReturnedEvenWhenMissing() {
        Assert.eq(cwd.resolve("missing.conf"), find("missing.conf", Map.of()).orElseThrow());
        Assert.eq(cwd.resolve("env-missing.conf"),
                find(null, Map.of("APPLOGGER_CONFIG", "env-missing.conf")).orElseThrow());
        Assert.isTrue(find("  ", Map.of("APPLOGGER_CONFIG", " ")).isEmpty(), "blank values are ignored");
    }

    @Test
    public void candidatesAreListedInOrder() {
        var list = ConfigLocator.candidates(cwd, dirs, appHome);
        Assert.eq(4, list.size());
        Assert.eq(cwd.resolve("applogger.conf"), list.get(0));
        Assert.eq(appHome.resolve("conf").resolve("applogger.conf"), list.get(3));
        Assert.eq(3, ConfigLocator.candidates(cwd, dirs, null).size());
    }
}
