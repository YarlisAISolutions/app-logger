/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigParser;
import com.yarlis.applogger.config.Match;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

public class ExampleConfigTest {

    /** The distributed example, found relative to the working directory (the repository root in CI). */
    private static Path distFile() {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path p = cwd; p != null; p = p.getParent()) {
            Path candidate = p.resolve("src").resolve("dist").resolve("conf").resolve("applogger.conf.example");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static Config parse(String text, Map<String, String> env) throws Exception {
        Path dir = Temp.dir();
        return ConfigParser.parse(text, dir.resolve("applogger.conf"), env::get, name -> null, dir);
    }

    @Test
    public void distFileMatchesTheEmbeddedCopy() throws Exception {
        Path dist = distFile();
        Assume.that(dist != null, "src/dist/conf/applogger.conf.example not found from " + Path.of("").toAbsolutePath());
        String onDisk = Files.readString(dist, StandardCharsets.UTF_8).replace("\r\n", "\n");
        Assert.eq(onDisk, ExampleConfig.text(), "ExampleConfig.java must be regenerated from " + dist);
        Assert.isFalse(onDisk.isEmpty(), "not empty");
        Assert.eq(0L, onDisk.chars().filter(c -> c > 0x7E && c != 0xA0).count(), "plain ASCII text");
    }

    @Test
    public void exampleParsesCleanly() throws Exception {
        Config c = parse(ExampleConfig.text(), Map.of());
        Assert.eq("127.0.0.1", c.server().host());
        Assert.eq(8765, c.server().port());
        Assert.isNull(c.server().token(), "token");
        Assert.eq(3, c.sources().size());

        SourceConfig tomcat = c.source("tomcat").orElseThrow();
        Assert.eq("/opt/tomcat/logs/catalina.*.log", tomcat.path(), "fallback used when CATALINA_BASE is unset");
        Assert.eq(500, tomcat.lines());
        Assert.eq(Duration.ofMinutes(1), tomcat.interval());
        Assert.eq(Match.NEWEST, tomcat.match());

        SourceConfig windows = c.source("orders-service").orElseThrow();
        Assert.eq("C:\\Program Files\\Acme Orders\\logs\\orders.log", windows.path());
        Assert.eq("windows-1252", windows.charset().name());

        SourceConfig nginx = c.source("nginx-errors").orElseThrow();
        Assert.eq(Match.ALL, nginx.match());
        Assert.eq(3, nginx.maxFiles());
        Assert.isTrue(nginx.include().matcher("\"GET / HTTP/1.1\" 502 0").find(), "include matches a 5xx");
        Assert.isFalse(nginx.include().matcher("\"GET / HTTP/1.1\" 200 0").find(), "include skips a 200");
        Assert.isTrue(nginx.exclude().matcher("GET /healthz").find(), "exclude matches health checks");

        Config withEnv = parse(ExampleConfig.text(), Map.of("CATALINA_BASE", "D:\\tomcat"));
        Assert.eq("D:\\tomcat/logs/catalina.*.log", withEnv.source("tomcat").orElseThrow().path());
    }

    @Test
    public void distFileParsesWithItsOwnLoader() throws Exception {
        Path dist = distFile();
        Assume.that(dist != null, "dist file not found");
        Path copy = Temp.dir().resolve("applogger.conf");
        Files.copy(dist, copy);
        Assert.eq(3, ConfigParser.load(copy).sources().size());
    }
}
