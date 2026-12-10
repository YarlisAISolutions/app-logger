/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.util.Platform;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A fake machine for service tests: any OS, on any OS. */
final class Fixture {

    final FakeCommandRunner runner = new FakeCommandRunner();
    final FakeFileFacts facts = new FakeFileFacts();
    final ServiceContext ctx = new ServiceContext();
    final Map<String, String> env = new HashMap<>();
    final Path home = Temp.dir();
    final Path root = Temp.dir();
    final Path work = Temp.dir();
    final Path config;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
    final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    Fixture(Platform.OS os) {
        ctx.os = os;
        ctx.home = home;
        ctx.env = env::get;
        ctx.cwd = work;
        ctx.runner = runner;
        ctx.facts = facts;
        ctx.fsRoot = root;
        ctx.tempDir = Temp.dir();
        // Hermetic: only programs the test created (everything lives under the temp directory)
        // exist, never the real whoami.exe or systemctl of the machine running the tests.
        ctx.programExists = path -> {
            Path real = ctx.real(path).toAbsolutePath().normalize();
            return real.startsWith(home.getParent()) && java.nio.file.Files.isRegularFile(real);
        };
        ctx.userName = "siri";
        ctx.sleeper = millis -> { };
        ctx.runsFromJar = true;
        ctx.appHome = null;
        ctx.nativeSupported = false;
        ctx.elevated = null;
        ctx.systemd = Boolean.TRUE;
        if (os == Platform.OS.WINDOWS) {
            ctx.java = Path.of("C:\\Program Files\\App Logger\\runtime\\bin\\java.exe");
            ctx.javaw = Path.of("C:\\Program Files\\App Logger\\runtime\\bin\\javaw.exe");
            ctx.appJar = Path.of("C:\\Program Files\\App Logger\\lib\\applogger.jar");
            env.put("USERDOMAIN", "CORP");
            env.put("USERNAME", "siri");
        } else {
            ctx.java = Path.of("/opt/app logger/runtime/bin/java");
            ctx.javaw = ctx.java;
            ctx.appJar = Path.of("/opt/app logger/lib/applogger.jar");
        }
        config = Temp.file(work, "applogger.conf", "[server]\nhost = 127.0.0.1\nport = 18765\n");
        runner.on("id -u", 0, "1000\n");
        runner.on("whoami", 0, "corp\\siri\n");
    }

    Fixture withCwd(Path cwd) {
        ctx.cwd = cwd;
        return this;
    }

    int run(String... args) {
        return ServiceCli.run(Arrays.asList(args), out, err, ctx);
    }

    String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    String all() {
        return "--- out ---\n" + out() + "\n--- err ---\n" + err() + "\n--- commands ---\n" + runner.joined();
    }

    /** Where {@code logical} lives under the fake file-system root. */
    Path real(Path logical) {
        return ctx.real(logical);
    }

    String joined() {
        return runner.joined();
    }

    List<String> commands() {
        return runner.lines();
    }
}
