/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public class AdHocConfigTest {

    private final Path cwd = Path.of("").toAbsolutePath();

    @Test
    public void derivesNames() {
        Assert.eq("catalina", AdHocConfig.deriveName("/opt/tomcat/logs/catalina.out"));
        Assert.eq("app", AdHocConfig.deriveName("C:\\Program Files\\My App\\logs\\app.log"));
        Assert.eq("my-app.2026-12-09", AdHocConfig.deriveName("logs/My App.2026-12-09.log"));
        Assert.eq("log", AdHocConfig.deriveName("logs/*.log"));
        Assert.eq("access", AdHocConfig.deriveName("/var/log/nginx/access*.log"));
        Assert.eq("syslog", AdHocConfig.deriveName("syslog"));
        Assert.eq("hidden", AdHocConfig.deriveName(".hidden"));
        Assert.eq("x.y", AdHocConfig.deriveName("x...y.log"));
        for (String path : new String[] {"ü.log", "--a--.log", "日本語.log", "a b c.txt", "/", ""}) {
            String name = AdHocConfig.deriveName(path);
            Assert.isTrue(SourceConfig.NAME.matcher(name).matches() && !name.contains(".."), path + " -> " + name);
        }
        Assert.isTrue(AdHocConfig.deriveName("x".repeat(200) + ".log").length() <= 64, "length capped");
    }

    @Test
    public void buildsDeduplicatedSources() throws Exception {
        Config c = AdHocConfig.build(List.of("a/app.log", "b/app.log", "app.txt", "other.log"), "50", "10s",
                "localhost", "0", "a-long-token", cwd);
        Assert.eq(List.of("app", "app-2", "app-3", "other"), c.sources().stream().map(SourceConfig::name).toList());
        SourceConfig s = c.sources().get(0);
        Assert.eq(50, s.lines());
        Assert.eq(Duration.ofSeconds(10), s.interval());
        Assert.eq(cwd, s.baseDir());
        Assert.eq("a/app.log", s.path());
        Assert.eq("localhost", c.server().host());
        Assert.eq(0, c.server().port());
        Assert.eq("a-long-token", c.server().token());
        Assert.isNull(c.file(), "no file");
    }

    @Test
    public void usesDefaults() throws Exception {
        Config c = AdHocConfig.build(List.of("x.log"), null, null, null, null, null, cwd);
        Assert.eq(8765, c.server().port());
        Assert.eq("127.0.0.1", c.server().host());
        Assert.isNull(c.server().token(), "token");
        Assert.eq(200, c.sources().get(0).lines());
        Assert.eq(Duration.ofMinutes(2), c.sources().get(0).interval());
    }

    @Test
    public void validatesOptions() {
        Assert.contains(Assert.throwsType(ConfigException.class,
                () -> AdHocConfig.build(List.of(), null, null, null, null, null, cwd)).getMessage(), "--file");
        Assert.contains(Assert.throwsType(ConfigException.class,
                () -> AdHocConfig.build(List.of("x"), "0", null, null, null, null, cwd)).getMessage(), "--lines");
        Assert.contains(Assert.throwsType(ConfigException.class,
                () -> AdHocConfig.build(List.of("x"), null, "1ms", null, null, null, cwd)).getMessage(), "--interval");
        Assert.contains(Assert.throwsType(ConfigException.class,
                () -> AdHocConfig.build(List.of("x"), null, null, null, "99999", null, cwd)).getMessage(), "--port");
        Assert.contains(Assert.throwsType(ConfigException.class,
                () -> AdHocConfig.build(List.of("x"), null, null, null, null, "short", cwd)).getMessage(), "--token");
        Assert.contains(Assert.throwsType(ConfigException.class,
                () -> AdHocConfig.build(List.of("x"), null, null, "a b", null, null, cwd)).getMessage(), "--host");
        Assert.contains(Assert.throwsType(ConfigException.class,
                () -> AdHocConfig.build(List.of(" "), null, null, null, null, null, cwd)).getMessage(), "empty");
    }
}
