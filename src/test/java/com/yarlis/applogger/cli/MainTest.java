/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.App;
import com.yarlis.applogger.Version;
import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.config.ConfigParser;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.atomic.AtomicReference;

public class MainTest {

    private static final String NL = System.lineSeparator();

    /** Result of one {@link Main#execute} call. */
    record Run(int code, String out, String err) {
    }

    static Run runWithInput(String stdin, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        InputStream in = new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8));
        int code = Main.execute(args, in, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    static Run run(String... args) {
        return runWithInput("", args);
    }

    private final Path dir = Temp.dir();

    private Path config(String body) {
        return Temp.file(dir, "applogger.conf", "[log]\nlevel = error\n" + body);
    }

    // ------------------------------------------------------------------ version + help

    @Test
    public void version() {
        for (String[] args : new String[][] {{"version"}, {"--version"}, {"-V"}}) {
            Run r = run(args);
            Assert.eq(0, r.code());
            Assert.isTrue(r.out().startsWith("App Logger " + Version.get() + NL), r.out());
            Assert.contains(r.out(), "Java " + System.getProperty("java.version"));
            Assert.contains(r.out(), System.getProperty("java.vendor"));
            Assert.contains(r.out(), com.yarlis.applogger.util.Platform.describe());
            Assert.eq("", r.err());
        }
        Assert.eq(2, run("version", "extra").code());
    }

    @Test
    public void help() {
        Run general = run("help");
        Assert.eq(0, general.code());
        Assert.contains(general.out(), "Usage: applogger [command] [options]");
        for (String cmd : new String[] {"setup", "init", "run", "check", "tail", "service", "version"}) {
            Assert.contains(general.out(), "  " + cmd);
            Run specific = run("help", cmd);
            Assert.eq(0, specific.code(), cmd);
            Assert.contains(specific.out(), "Usage: applogger " + cmd);
        }
        for (String cmd : new String[] {"start", "stop", "restart"}) {
            Assert.contains(general.out(), "start | stop | restart");
            Run specific = run("help", cmd);
            Assert.eq(0, specific.code(), cmd);
            Assert.contains(specific.out(), "Usage: applogger start");
            Assert.contains(specific.out(), "applogger " + cmd + " ");
            Assert.eq(specific.out(), run(cmd, "--help").out());
        }
        Assert.eq(general.out(), run("--help").out());
        Assert.eq(general.out(), run("-h").out());
        Run runHelp = run("run", "--help");
        Assert.eq(0, runHelp.code());
        Assert.contains(runHelp.out(), "--interval D");
        Assert.contains(run("tail", "-h").out(), "Usage: applogger tail");
        Assert.contains(run("check", "--config", "x", "--help").out(), "Usage: applogger check");
    }

    @Test
    public void badUsageIsExitCode2() {
        String[][] cases = {
            {"frobnicate"},
            {"help", "frobnicate"},
            {"help", "run", "tail"},
            {"run", "--bogus"},
            {"run", "extra-argument"},
            {"run", "--lines", "5"},
            {"run", "--file", "a.log", "--config", "x.conf"},
            {"run", "--config"},
            {"run", "--config", "a", "--config", "b"},
            {"init", "--force=yes"},
            {"tail"},
            {"tail", "a", "b", "--config", "x"},
            {"tail", "--file", "a.log", "src"},
            {"check", "-x"},
            {"setup", "positional"},
        };
        for (String[] args : cases) {
            Run r = run(args);
            Assert.eq(2, r.code(), String.join(" ", args) + " -> " + r.err());
            Assert.isTrue(r.err().startsWith("applogger: "), r.err());
        }
    }

    @Test
    public void startStopRestartAreServiceShortcuts() {
        for (String cmd : new String[] {"start", "stop", "restart"}) {
            // Usage errors are found before the OS is touched, and match the long form.
            for (String[] tail : new String[][] {{"--bogus"}, {"extra"}, {"--scope", "everyone"}, {"--dry-run"}}) {
                String[] shortForm = new String[tail.length + 1];
                String[] longForm = new String[tail.length + 2];
                shortForm[0] = cmd;
                longForm[0] = "service";
                longForm[1] = cmd;
                System.arraycopy(tail, 0, shortForm, 1, tail.length);
                System.arraycopy(tail, 0, longForm, 2, tail.length);
                Run s = run(shortForm);
                Run l = run(longForm);
                Assert.eq(2, s.code(), String.join(" ", shortForm) + " -> " + s.err());
                Assert.eq(l.err(), s.err());
                Assert.eq(l.out(), s.out());
                Assert.contains(s.err(), "See 'applogger service help'.");
            }
        }
    }

    // ------------------------------------------------------------------ check

    @Test
    public void checkPrintsATable() throws Exception {
        Temp.file(dir, "app.log", "one\ntwo\n");
        Path a = Temp.file(dir, "logs/a-1.log", "x\n");
        Files.setLastModifiedTime(a, FileTime.fromMillis(1_000_000_000_000L));
        Temp.file(dir, "logs/a-2.log", "y\n");
        Path conf = config("[source:app]\npath = app.log\nlines = 50\ninterval = 30s\n"
                + "[source:gone]\npath = nope.log\n"
                + "[source:many]\npath = logs/a-*.log\nmatch = all\n");
        Run r = run("check", "--config", conf.toString());
        Assert.eq(0, r.code(), r.err());
        Assert.contains(r.out(), "Config:  " + conf);
        Assert.contains(r.out(), "Server:  http://127.0.0.1:8765/  (no token, this machine only)");
        String[] lines = r.out().split(NL);
        String header = null;
        for (String line : lines) {
            if (line.startsWith("SOURCE")) {
                header = line;
            }
        }
        Assert.notNull(header, "table header in " + r.out());
        for (String column : new String[] {"FILE", "STATUS", "SIZE", "LINES", "INTERVAL"}) {
            Assert.contains(header, column);
        }
        Assert.isTrue(r.out().matches("(?s).*app +" + java.util.regex.Pattern.quote(dir.resolve("app.log").toString())
                + " +ok +8 B +50 +30s.*"), r.out());
        Assert.isTrue(r.out().matches("(?s).*gone +nope\\.log +missing +- +200 +2m.*"), r.out());
        Assert.contains(r.out(), dir.resolve("logs").resolve("a-1.log").toString());
        Assert.contains(r.out(), dir.resolve("logs").resolve("a-2.log").toString());
        Assert.contains(r.out(), "Configuration OK: 3 sources, 1 without a matching file yet");
    }

    @Test
    public void checkReportsConfigErrorsWithFileAndLine() {
        Path conf = config("[source:app]\npath = a.log\nlines = lots\nbogus = 1\n");
        Run r = run("check", "--config", conf.toString());
        Assert.eq(2, r.code());
        Assert.contains(r.err(), conf + ":5: lines: 'lots' is not a whole number");
        Assert.contains(r.err(), conf + ":6: unknown key 'bogus'");
        Assert.eq("", r.out());

        Run missing = run("check", "--config", dir.resolve("absent.conf").toString());
        Assert.eq(2, missing.code());
        Assert.contains(missing.err(), "absent.conf: file not found");

        Path open = Temp.file(dir, "open.conf", "[server]\nhost = 0.0.0.0\n[source:a]\npath = a.log\n");
        Run guard = run("check", "--config", open.toString());
        Assert.eq(2, guard.code());
        Assert.contains(guard.err(), "no token is set");
    }

    // ------------------------------------------------------------------ tail

    @Test
    public void tailASource() {
        Temp.file(dir, "app.log", "1\n2\n3\n4\n5\n");
        Path conf = config("[source:app]\npath = app.log\nlines = 3\n");
        Run r = run("tail", "--config", conf.toString(), "app");
        Assert.eq(0, r.code(), r.err());
        Assert.eq("3" + NL + "4" + NL + "5" + NL, r.out());
        Assert.eq("2" + NL + "3" + NL + "4" + NL + "5" + NL,
                run("tail", "--config", conf.toString(), "app", "--lines", "4").out());
        Assert.eq("5" + NL, run("tail", "app", "--lines=1", "--config=" + conf).out());

        Run unknown = run("tail", "--config", conf.toString(), "nope");
        Assert.eq(2, unknown.code());
        Assert.contains(unknown.err(), "unknown source 'nope' (configured: app)");
        Assert.eq(2, run("tail", "--config", conf.toString(), "app", "--lines", "0").code());
    }

    @Test
    public void tailAFileDirectly() {
        Path log = Temp.file(dir, "direct log.txt", "a\r\nb\r\nc");
        Run r = run("tail", "--file", log.toString(), "--lines", "2");
        Assert.eq(0, r.code(), r.err());
        Assert.eq("b" + NL + "c" + NL, r.out());

        Run missing = run("tail", "--file", dir.resolve("nope.log").toString());
        Assert.eq(1, missing.code());
        Assert.contains(missing.err(), "no file matches");
    }

    @Test
    public void tailSeveralFilesPrintsHeaders() throws Exception {
        Path a = Temp.file(dir, "a.log", "a1\n");
        Files.setLastModifiedTime(a, FileTime.fromMillis(1_000_000_000_000L));
        Path b = Temp.file(dir, "b.log", "b1\n");
        Path conf = config("[source:both]\npath = *.log\nmatch = all\n");
        Run r = run("tail", "--config", conf.toString(), "both");
        Assert.eq(0, r.code(), r.err());
        Assert.eq("==> " + b + " <==" + NL + "b1" + NL + NL + "==> " + a + " <==" + NL + "a1" + NL, r.out());
    }

    // ------------------------------------------------------------------ init

    @Test
    public void initWritesTheExampleAndRefusesToOverwrite() throws Exception {
        Path target = dir.resolve("sub dir").resolve("my.conf");
        Run r = run("init", "--config", target.toString());
        Assert.eq(0, r.code(), r.err());
        Assert.contains(r.out(), "Wrote " + target);
        String written = Files.readString(target);
        Assert.eq(ExampleConfig.text().replace("\n", NL), written);
        Config parsed = ConfigParser.load(target);
        Assert.eq(3, parsed.sources().size());

        Files.writeString(target, "mine");
        Run again = run("init", "--config", target.toString());
        Assert.eq(1, again.code());
        Assert.contains(again.err(), "already exists; use --force");
        Assert.eq("mine", Files.readString(target));

        Run forced = run("init", "--config", target.toString(), "--force");
        Assert.eq(0, forced.code(), forced.err());
        Assert.eq(written, Files.readString(target));
    }

    // ------------------------------------------------------------------ run

    @Test
    public void runAdHocServesAndStopsCleanly() throws Exception {
        Path log = Temp.file(dir, "server.log", "first\n");
        Temp.file(dir, "other dir/server.log", "second\n");
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        RunCommand.onStarted = app -> {
            try {
                Assert.eq(2, app.config().sources().size());
                Assert.eq("server", app.config().sources().get(0).name());
                Assert.eq("server-2", app.config().sources().get(1).name());
                // the first scheduled scan may still hold the source: refresh then answers at once, so poll
                String text = fetch(app, "/api/v1/sources/server-2?refresh=true");
                for (int i = 0; i < 100 && !text.contains("\"status\":\"ok\""); i++) {
                    Thread.sleep(50);
                    text = fetch(app, "/api/v1/sources/server-2");
                }
                body.set(text);
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                app.close();
            }
        };
        try {
            Run r = run("run", "--file", log.toString(), "--file", dir.resolve("other dir").resolve("server.log")
                    .toString(), "--port", "0", "--lines", "5", "--interval", "1h");
            Assert.eq(0, r.code(), r.err());
        } finally {
            RunCommand.onStarted = null;
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        Assert.contains(body.get(), "\"lines\":[\"second\"]");
    }

    @Test
    public void runWithAConfigFile() {
        Temp.file(dir, "app.log", "x\n");
        Path conf = config("[server]\nport = 0\n[source:app]\npath = app.log\n");
        AtomicReference<Integer> port = new AtomicReference<>();
        RunCommand.onStarted = app -> {
            port.set(app.port());
            app.close();
        };
        try {
            Run r = run("run", "--config", conf.toString());
            Assert.eq(0, r.code(), r.err());
        } finally {
            RunCommand.onStarted = null;
        }
        Assert.isTrue(port.get() != null && port.get() > 0, "started on " + port.get());
    }

    /** A clock the test moves by hand; 2026-12-14 is a Monday. */
    private static final class TestClock extends java.time.Clock {
        private volatile java.time.Instant now;

        TestClock(String localDateTime) {
            set(localDateTime);
        }

        void set(String localDateTime) {
            now = java.time.LocalDateTime.parse(localDateTime).toInstant(java.time.ZoneOffset.UTC);
        }

        @Override
        public java.time.ZoneId getZone() {
            return java.time.ZoneOffset.UTC;
        }

        @Override
        public java.time.Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public java.time.Instant instant() {
            return now;
        }
    }

    @Test
    public void runOutsideItsWindowExitsCleanlyWithoutStarting() throws Exception {
        Path log = Temp.file(dir, "window.log", "line\n");
        java.time.Clock before = RunCommand.clock;
        RunCommand.clock = new TestClock("2026-12-14T07:00:00");
        RunCommand.onStarted = app -> {
            throw new AssertionError("must not start outside the window");
        };
        try {
            Run r = run("run", "--file", log.toString(), "--port", "0", "--window", "08:00-18:00", "--days", "mon-fri");
            Assert.eq(0, r.code(), r.err());
        } finally {
            RunCommand.onStarted = null;
            RunCommand.clock = before;
        }
    }

    @Test
    public void runStopsWhenItsWindowEnds() throws Exception {
        Path log = Temp.file(dir, "window.log", "line\n");
        java.time.Clock before = RunCommand.clock;
        long pollBefore = RunCommand.windowPollMillis;
        TestClock clock = new TestClock("2026-12-14T17:59:00");
        RunCommand.clock = clock;
        RunCommand.windowPollMillis = 50;
        AtomicReference<String> health = new AtomicReference<>();
        // Listening inside the window; then the wall clock passes its end and nobody calls close().
        RunCommand.onStarted = app -> {
            try {
                health.set(fetch(app, "/api/v1/health"));
            } catch (Exception e) {
                health.set(String.valueOf(e));
            }
            clock.set("2026-12-14T18:00:00");
        };
        try {
            Run r = run("run", "--file", log.toString(), "--port", "0", "--window", "08:00-18:00");
            Assert.eq(0, r.code(), r.err());
            Assert.contains(health.get(), "\"status\":\"UP\"");
        } finally {
            RunCommand.onStarted = null;
            RunCommand.clock = before;
            RunCommand.windowPollMillis = pollBefore;
        }
    }

    @Test
    public void runWindowOptionsAreChecked() throws Exception {
        Path log = Temp.file(dir, "window.log", "line\n");
        Run days = run("run", "--file", log.toString(), "--days", "mon-fri");
        Assert.eq(2, days.code());
        Assert.contains(days.err(), "--days only applies together with --window HH:MM-HH:MM");
        Run bad = run("run", "--file", log.toString(), "--window", "25:00-26:00");
        Assert.eq(2, bad.code());
        Assert.contains(bad.err(), "25:00 is not a time of day");
    }

    @Test
    public void runFailsClearlyWhenThePortIsInUse() throws Exception {
        Path log = Temp.file(dir, "app.log", "x\n");
        try (ServerSocket taken = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Run r = run("run", "--file", log.toString(), "--port", String.valueOf(taken.getLocalPort()));
            Assert.eq(1, r.code());
            Assert.contains(r.err(), "already in use");
            Assert.eq(1, r.err().trim().split(NL).length, "one line: " + r.err());
        }
    }

    @Test
    public void runRefusesAnOpenBindWithoutAToken() {
        Path log = Temp.file(dir, "app.log", "x\n");
        Run r = run("run", "--file", log.toString(), "--port", "0", "--host", "0.0.0.0");
        Assert.eq(2, r.code());
        Assert.contains(r.err(), "needs a token (--token, or the APPLOGGER_TOKEN environment variable");
    }

    @Test
    public void runWithMissingOrInvalidConfig() {
        Run missing = run("run", "--config", dir.resolve("none.conf").toString());
        Assert.eq(2, missing.code());
        Assert.contains(missing.err(), "none.conf: file not found");
        Run invalidOption = run("run", "--file", "a.log", "--lines", "0");
        Assert.eq(2, invalidOption.code());
        Assert.contains(invalidOption.err(), "--lines");
    }

    @Test
    public void optionShorthandRunsRun() {
        Path log = Temp.file(dir, "app.log", "x\n");
        AtomicReference<String> name = new AtomicReference<>();
        RunCommand.onStarted = app -> {
            name.set(app.config().sources().get(0).name());
            app.close();
        };
        try {
            Assert.eq(0, run("--file", log.toString(), "--port", "0").code());
        } finally {
            RunCommand.onStarted = null;
        }
        Assert.eq("app", name.get());
    }

    @Test
    public void adHocTokenComesFromTheEnvironment() {
        Path log = Temp.file(dir, "app.log", "x\n");
        java.util.function.Function<String, String> before = RunCommand.env;
        AtomicReference<String> token = new AtomicReference<>();
        RunCommand.onStarted = app -> {
            token.set(app.config().server().token());
            app.close();
        };
        try {
            RunCommand.env = name -> name.equals("APPLOGGER_TOKEN") ? "from-the-env-123" : null;
            Assert.eq(0, run("run", "--file", log.toString(), "--port", "0").code());
            Assert.eq("from-the-env-123", token.get());
            Assert.eq(0, run("run", "--file", log.toString(), "--port", "0", "--token", "from-the-flag-1").code());
            Assert.eq("from-the-flag-1", token.get(), "--token wins over the environment");
            RunCommand.env = name -> name.equals("APPLOGGER_TOKEN") ? "short" : null;
            Run bad = run("run", "--file", log.toString(), "--port", "0");
            Assert.eq(2, bad.code());
            Assert.contains(bad.err(), "8 to 256 characters");
        } finally {
            RunCommand.env = before;
            RunCommand.onStarted = null;
        }
    }

    @Test
    public void helpRunWarnsAboutTokensOnTheCommandLine() {
        String text = run("help", "run").out().replace(NL, " ").replaceAll(" +", " ");
        Assert.contains(text, "visible to other local users in the process list");
        Assert.contains(text, "APPLOGGER_TOKEN");
    }

    @Test
    public void tailOutputCannotCarryTerminalEscapes() {
        Path log = Temp.file(dir, "evil.log", "a\u001b]0;pwned\u0007b\tc\u009bd\n");
        Run r = run("tail", "--file", log.toString());
        Assert.eq(0, r.code(), r.err());
        Assert.eq("a\uFFFD]0;pwned\uFFFDb\tc\uFFFDd" + NL, r.out());
    }

    @Test
    public void checkShowsCorsAndFollowSymlinks() throws Exception {
        Temp.file(dir, "app.log", "x\n");
        Path conf = config("[server]\ntoken = abcdefgh-123\ncors-origin = https://dash.example.com\n"
                + "[source:app]\npath = app.log\nfollow-symlinks = true\n[source:other]\npath = app.log\n");
        Run r = run("check", "--config", conf.toString());
        Assert.eq(0, r.code(), r.err());
        Assert.contains(r.out(), "(token required, browsers on https://dash.example.com may call the API)");
        Assert.notContains(r.out(), "this machine only");
        Assert.contains(r.out(), "follow-symlinks = true (symbolic links are tailed) for: app" + NL);

        Path plain = Temp.file(dir, "plain.conf", "[source:app]\npath = app.log\n");
        Run p = run("check", "--config", plain.toString());
        Assert.contains(p.out(), "(no token, this machine only)");
        Assert.notContains(p.out(), "follow-symlinks");
    }

    static String fetch(App app, String path) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) URI.create(
                "http://127.0.0.1:" + app.port() + path).toURL().openConnection();
        try (InputStream in = c.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }
}
