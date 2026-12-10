/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Log;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ConfigParserTest {

    private final Path dir = Temp.dir();
    private final Path file = dir.resolve("applogger.conf");
    private final Path home = dir.resolve("home");
    private final Map<String, String> env = new HashMap<>();
    private final Map<String, String> props = new HashMap<>();

    private Config parse(String text) throws ConfigException {
        return ConfigParser.parse(text, file, env::get, props::get, home);
    }

    /** Parses and expects exactly one problem on {@code line} whose message contains {@code fragment}. */
    private void expectError(String text, int line, String fragment) {
        ConfigException e = Assert.throwsType(ConfigException.class, () -> parse(text));
        Assert.eq(1, e.problems().size(), "problems: " + e.getMessage());
        ConfigException.Problem p = e.problems().get(0);
        Assert.eq(line, p.line(), "line of '" + p.message() + "'");
        Assert.contains(p.message(), fragment);
        Assert.eq(file.toString(), p.file());
        if (line > 0) {
            Assert.isTrue(e.getMessage().startsWith(file + ":" + line + ": "), e.getMessage());
        }
    }

    private static String src(String body) {
        return "[source:app]\npath = app.log\n" + body;
    }

    @Test
    public void minimalConfigUsesDefaults() throws Exception {
        Config c = parse("[source:app]\npath = app.log\n");
        Assert.eq(file.toAbsolutePath().normalize(), c.file());
        Assert.eq("127.0.0.1", c.server().host());
        Assert.eq(8765, c.server().port());
        Assert.isNull(c.server().token(), "token");
        Assert.isFalse(c.server().allowAnonymous(), "allow-anonymous");
        Assert.isTrue(c.server().dashboard(), "dashboard");
        Assert.isNull(c.server().corsOrigin(), "cors");
        Assert.eq(Defaults.DEFAULT, c.defaults());
        Assert.eq(Log.Level.INFO, c.log().level());
        Assert.isNull(c.log().file(), "log file");
        Assert.eq(5L * 1024 * 1024, c.log().maxSize());
        Assert.eq(3, c.log().keep());
        SourceConfig s = c.sources().get(0);
        Assert.eq("app", s.name());
        Assert.eq("app", s.label());
        Assert.eq("app.log", s.path());
        Assert.eq(dir, s.baseDir());
        Assert.eq(200, s.lines());
        Assert.eq(Duration.ofMinutes(2), s.interval());
        Assert.eq(StandardCharsets.UTF_8, s.charset());
        Assert.eq(8192, s.maxLineLength());
        Assert.eq(16L * 1024 * 1024, s.maxScanBytes());
        Assert.eq(Match.NEWEST, s.match());
        Assert.eq(10, s.maxFiles());
        Assert.isNull(s.include(), "include");
        Assert.isNull(s.exclude(), "exclude");
    }

    @Test
    public void specExampleParses() throws Exception {
        String text = String.join("\n",
                "# App Logger configuration",
                "",
                "[server]",
                "host = 127.0.0.1",
                "port = 8765",
                "token =",
                "allow-anonymous = false",
                "dashboard = true",
                "cors-origin =",
                "",
                "[defaults]",
                "lines = 200",
                "interval = 2m",
                "charset = UTF-8",
                "max-line-length = 8192",
                "max-scan-bytes = 16MB",
                "match = newest",
                "max-files = 10",
                "",
                "[log]",
                "level = info",
                "file =",
                "max-size = 5MB",
                "keep = 3",
                "",
                "[source:tomcat]",
                "label = Tomcat (catalina)",
                "path = C:\\Program Files\\Apache\\Tomcat 10\\logs\\catalina.*.log",
                "lines = 500",
                "interval = 1m",
                "include = ERROR|WARN|Exception",
                "exclude = HealthCheck",
                "");
        Config c = parse(text);
        SourceConfig s = c.source("tomcat").orElseThrow();
        Assert.eq("Tomcat (catalina)", s.label());
        Assert.eq("C:\\Program Files\\Apache\\Tomcat 10\\logs\\catalina.*.log", s.path());
        Assert.isTrue(s.isGlob(), "glob");
        Assert.eq(500, s.lines());
        Assert.eq(Duration.ofMinutes(1), s.interval());
        Assert.eq("ERROR|WARN|Exception", s.include().pattern());
        Assert.eq("HealthCheck", s.exclude().pattern());
        Assert.isFalse(c.server().authRequired(), "no token");
    }

    @Test
    public void windowsPathsAreKeptLiterally() throws Exception {
        Config c = parse("[source:a]\npath = C:\\Program Files\\My App\\logs\\app.log\n"
                + "[source:b]\npath = \\\\server\\share\\logs\\b.log\n"
                + "[source:c]\npath = D:\\new\\table\\x.log\n");
        Assert.eq("C:\\Program Files\\My App\\logs\\app.log", c.sources().get(0).path());
        Assert.eq("\\\\server\\share\\logs\\b.log", c.sources().get(1).path());
        Assert.eq("D:\\new\\table\\x.log", c.sources().get(2).path(), "\\n and \\t are not escapes");
    }

    @Test
    public void defaultsAreInheritedAndOverridden() throws Exception {
        Config c = parse(String.join("\n",
                "[source:first]",
                "path = a.log",
                "[defaults]",   // after the source: order does not matter
                "lines = 50",
                "interval = 10s",
                "charset = ISO-8859-1",
                "max-line-length = 100",
                "max-scan-bytes = 64KB",
                "match = all",
                "max-files = 3",
                "[source:second]",
                "path = b.log",
                "lines = 7",
                "interval = 500ms",
                "charset = windows-1252",
                "max-line-length = 64",
                "max-scan-bytes = 4KB",
                "match = newest",
                "max-files = 50"));
        SourceConfig first = c.sources().get(0);
        Assert.eq(50, first.lines());
        Assert.eq(Duration.ofSeconds(10), first.interval());
        Assert.eq("ISO-8859-1", first.charset().name());
        Assert.eq(100, first.maxLineLength());
        Assert.eq(64L * 1024, first.maxScanBytes());
        Assert.eq(Match.ALL, first.match());
        Assert.eq(3, first.maxFiles());
        SourceConfig second = c.sources().get(1);
        Assert.eq(7, second.lines());
        Assert.eq(Duration.ofMillis(500), second.interval());
        Assert.eq("windows-1252", second.charset().name());
        Assert.eq(64, second.maxLineLength());
        Assert.eq(4096L, second.maxScanBytes());
        Assert.eq(Match.NEWEST, second.match());
        Assert.eq(50, second.maxFiles());
    }

    @Test
    public void followSymlinksDefaultsToFalseAndIsInherited() throws Exception {
        Assert.isFalse(Defaults.DEFAULT.followSymlinks(), "off by default");
        Config off = parse(src(""));
        Assert.isFalse(off.sources().get(0).followSymlinks(), "source default");
        Config on = parse("[defaults]\nfollow-symlinks = yes\n[source:a]\npath = a.log\n"
                + "[source:b]\npath = b.log\nfollow-symlinks = false\n");
        Assert.isTrue(on.defaults().followSymlinks(), "defaults");
        Assert.isTrue(on.sources().get(0).followSymlinks(), "inherited");
        Assert.isFalse(on.sources().get(1).followSymlinks(), "overridden");
        Assert.isTrue(on.sources().get(0).withLines(3).followSymlinks(), "kept by withLines");
    }

    @Test
    public void tokenRulesAndCors() throws Exception {
        Config ok = parse("[server]\ntoken = " + "~".repeat(256) + "\ncors-origin = https://a.example\n" + src(""));
        Assert.eq(256, ok.server().token().length());
        Assert.eq("https://a.example", ok.server().corsOrigin());
        Assert.eq("A!#$%&'()*+,-./:;<=>?@[]^_`{|}~z",
                parse("[server]\ntoken = A!#$$%&'()*+,-./:;<=>?@[]^_`{|}~z\n" + src("")).server().token());
        Assert.isNull(ServerConfig.tokenProblem("abcdefgh"), "8 is fine");
        Assert.notNull(ServerConfig.tokenProblem("abcdefg"), "7 is not");
        Assert.notNull(ServerConfig.tokenProblem("abcd\tefgh"), "tab");
    }

    @Test
    public void commentsBlankLinesAndHashInsideValues() throws Exception {
        Config c = parse(String.join("\n",
                "# comment",
                "   ; another comment",
                "",
                "   ",
                "[source:app]",
                "  # indented comment",
                "path = logs/app#1.log",
                "label = Build #42 ; not a comment",
                "include = a=b"));
        SourceConfig s = c.sources().get(0);
        Assert.eq("logs/app#1.log", s.path());
        Assert.eq("Build #42 ; not a comment", s.label());
        Assert.eq("a=b", s.include().pattern(), "split at the first '='");
    }

    @Test
    public void bomAndCrlfAreHandled() throws Exception {
        Config c = parse("\uFEFF[server]\r\nport = 9000\r\n\r\n[source:app]\r\npath = C:\\logs\\app.log\r\n");
        Assert.eq(9000, c.server().port());
        Assert.eq("C:\\logs\\app.log", c.sources().get(0).path());
    }

    @Test
    public void sectionAndKeyNamesAreCaseInsensitiveButSourceNamesAreNot() throws Exception {
        Config c = parse(String.join("\n",
                "[SERVER]",
                "Port = 9001",
                "[ Source:App ]",
                "PATH = a.log",
                "[source:app]",
                "path = b.log"));
        Assert.eq(9001, c.server().port());
        Assert.eq(2, c.sources().size());
        Assert.eq("App", c.sources().get(0).name());
        Assert.eq("app", c.sources().get(1).name());
        Assert.isTrue(c.source("APP").isEmpty(), "lookup is case-sensitive");
    }

    @Test
    public void emptyValueMeansNotSet() throws Exception {
        Config c = parse("[server]\ntoken =\nport =\nhost =\n[defaults]\nlines =\n" + src("label =\ninclude =\n"));
        Assert.isNull(c.server().token(), "token");
        Assert.eq(8765, c.server().port());
        Assert.eq("127.0.0.1", c.server().host());
        Assert.eq(200, c.sources().get(0).lines());
        Assert.eq("app", c.sources().get(0).label());
        Assert.isNull(c.sources().get(0).include(), "include");
    }

    @Test
    public void serverSectionValues() throws Exception {
        Config c = parse("[server]\nhost = 0.0.0.0\nport = 0\ntoken = s3cret-token\nallow-anonymous = yes\n"
                + "dashboard = off\ncors-origin = https://example.com\n" + src(""));
        ServerConfig s = c.server();
        Assert.eq("0.0.0.0", s.host());
        Assert.eq(0, s.port());
        Assert.eq("s3cret-token", s.token());
        Assert.isTrue(s.authRequired(), "auth");
        Assert.isTrue(s.allowAnonymous(), "anonymous");
        Assert.isFalse(s.dashboard(), "dashboard");
        Assert.eq("https://example.com", s.corsOrigin());
        Assert.notContains(s.toString(), "s3cret");
    }

    @Test
    public void logSection() throws Exception {
        Config c = parse("[log]\nlevel = DEBUG\nfile = logs/applogger.log\nmax-size = 1MB\nkeep = 0\n" + src(""));
        Assert.eq(Log.Level.DEBUG, c.log().level());
        Assert.eq(dir.resolve("logs").resolve("applogger.log"), c.log().file());
        Assert.eq(1024L * 1024, c.log().maxSize());
        Assert.eq(0, c.log().keep());
    }

    @Test
    public void variablesAreExpanded() throws Exception {
        env.put("LOG_DIR", "/var/log/app");
        env.put("EMPTY", "");
        props.put("user.name", "siri");
        props.put("LOG_DIR", "ignored-because-env-wins");
        Config c = parse(String.join("\n",
                "[server]",
                "token = ${MISSING_TOKEN:-fallback-token}",
                "[source:app]",
                "path = ${LOG_DIR}/app.log",
                "label = ${user.name} costs $$5 and ${EMPTY:-was empty} and $ alone and ${EMPTY}end",
                "include = ^\\d+$"));
        Assert.eq("fallback-token", c.server().token());
        Assert.eq("/var/log/app/app.log", c.sources().get(0).path());
        Assert.eq("siri costs $5 and was empty and $ alone and end", c.sources().get(0).label());
        Assert.eq("^\\d+$", c.sources().get(0).include().pattern(), "a trailing $ is literal");
    }

    @Test
    public void unsetVariableIsAnErrorWithItsLine() {
        expectError("[source:app]\n\npath = ${NOPE_NOT_SET}/x.log\n", 3, "'NOPE_NOT_SET' is not set");
        expectError("[source:app]\npath = ${UNCLOSED/x.log\n", 2, "unclosed");
        expectError("[source:app]\npath = ${bad name}\n", 2, "invalid variable name");
        expectError("[source:app]\npath = ${}\n", 2, "invalid variable name");
    }

    @Test
    public void homeIsExpandedForPathAndLogFileOnly() throws Exception {
        Config c = parse(String.join("\n",
                "[log]",
                "file = ~/logs/own.log",
                "[source:a]",
                "path = ~/logs/a.log",
                "label = ~/not-expanded",
                "[source:b]",
                "path = ~\\logs\\b.log",
                "[source:c]",
                "path = ~",
                "[source:d]",
                "path = ~other/d.log"));
        String sep = home.getFileSystem().getSeparator();
        Assert.eq(home + sep + "logs/a.log", c.sources().get(0).path());
        Assert.eq("~/not-expanded", c.sources().get(0).label());
        Assert.eq(home + sep + "logs\\b.log", c.sources().get(1).path());
        Assert.eq(home.toString(), c.sources().get(2).path());
        Assert.eq("~other/d.log", c.sources().get(3).path());
        Assert.eq(home.resolve("logs").resolve("own.log"), c.log().file());
    }

    @Test
    public void relativePathsResolveAgainstTheConfigDirectory() throws Exception {
        Config c = parse(src(""));
        Assert.eq(dir, c.sources().get(0).baseDir());
        Config inMemory = ConfigParser.parse(src(""), null, env::get, props::get, home);
        Assert.eq(Path.of("").toAbsolutePath(), inMemory.sources().get(0).baseDir());
        Assert.isNull(inMemory.file(), "no file");
    }

    @Test
    public void sourceOrderIsPreserved() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String name : List.of("zeta", "alpha", "mid", "Beta")) {
            sb.append("[source:").append(name).append("]\npath = ").append(name).append(".log\n");
        }
        Config c = parse(sb.toString());
        Assert.eq(List.of("zeta", "alpha", "mid", "Beta"), c.sources().stream().map(SourceConfig::name).toList());
    }

    @Test
    public void validSourceNames() throws Exception {
        String longName = "a".repeat(64);
        Config c = parse("[source:A1]\npath = x\n[source:my.app_2-x]\npath = y\n[source:" + longName + "]\npath = z\n");
        Assert.eq(3, c.sources().size());
    }

    @Test
    public void structuralErrors() {
        expectError("[source:app]\npath = a\n[bogus]\n", 3, "unknown section [bogus]");
        expectError("[source:app]\npath = a\nfoo = 1\n", 3, "unknown key 'foo' in [source:app]");
        expectError("[server]\npath = a\n" + src(""), 2, "unknown key 'path' in [server]");
        expectError("[defaults]\ninclude = a\n" + src(""), 2, "unknown key 'include' in [defaults]");
        expectError("[source:app]\npath = a\nlines = 1\nLINES = 2\n", 4, "duplicate key 'lines'");
        expectError("[source:app]\npath = a\n[source:app]\npath = b\n", 3, "duplicate source name 'app'");
        expectError("[server]\n[server]\n" + src(""), 2, "duplicate section [server]");
        expectError("port = 1\n" + src(""), 1, "must be inside a section");
        expectError("[source:app]\npath = a\njust some words\n", 3, "expected 'key = value'");
        expectError("[source:app]\npath = a\n= value\n", 3, "missing key");
        expectError("[source:app\npath = a\n" + src(""), 1, "malformed section header");
        expectError("[source:-bad]\npath = a\n" + src(""), 1, "invalid source name");
        expectError("[source:]\npath = a\n" + src(""), 1, "invalid source name");
        expectError("[source:has space]\npath = a\n" + src(""), 1, "invalid source name");
        expectError("[source:" + "a".repeat(65) + "]\npath = a\n" + src(""), 1, "invalid source name");
        expectError("[source:a..b]\npath = a\n" + src(""), 1, "'..'");
        expectError("[source:app]\nlabel = x\n", 1, "needs a 'path'");
        expectError("[source:app]\npath =\n", 1, "needs a 'path'");
        expectError("[server]\nport = 1\n", 0, "no sources configured");
        expectError("", 0, "no sources configured");
    }

    @Test
    public void valueErrors() {
        expectError("[server]\nport = 70000\n" + src(""), 2, "port: 70000 is out of range");
        expectError("[server]\nport = http\n" + src(""), 2, "not a whole number");
        expectError("[server]\ntoken = short\n" + src(""), 2, "token: must be 8 to 256 characters long");
        expectError("[server]\ntoken = " + "t".repeat(257) + "\n" + src(""), 2, "8 to 256 characters");
        expectError("[server]\ntoken = has a space\n" + src(""), 2, "printable ASCII characters without spaces");
        expectError("[server]\ntoken = pässwörd-123\n" + src(""), 2, "printable ASCII");
        expectError("[server]\ncors-origin = https://x.example\n" + src(""), 2,
                "cors-origin needs a token: without one any website could read the logs through the visitor's"
                        + " browser");
        expectError(src("follow-symlinks = sometimes\n"), 3, "follow-symlinks: 'sometimes' is not a boolean");
        expectError("[server]\nhost = my host\n" + src(""), 2, "must not contain spaces");
        expectError("[server]\ndashboard = maybe\n" + src(""), 2, "not a boolean");
        expectError("[server]\nallow-anonymous = 2\n" + src(""), 2, "not a boolean");
        expectError(src("lines = 0\n"), 3, "lines: 0 is out of range (1 to 10000)");
        expectError(src("lines = 10001\n"), 3, "out of range");
        expectError("[defaults]\ninterval = 100ms\n" + src(""), 2, "interval");
        expectError(src("interval = 2 weeks\n"), 3, "not a duration");
        expectError(src("charset = KLINGON-8\n"), 3, "not supported");
        expectError(src("charset = bad name!\n"), 3, "not supported");
        expectError(src("max-line-length = 63\n"), 3, "out of range");
        expectError(src("max-line-length = 1048577\n"), 3, "out of range");
        expectError(src("max-scan-bytes = 4095\n"), 3, "max-scan-bytes");
        expectError(src("max-scan-bytes = 2GB\n"), 3, "max-scan-bytes");
        expectError(src("max-scan-bytes = lots\n"), 3, "not a size");
        expectError(src("match = latest\n"), 3, "'newest' or 'all'");
        expectError(src("max-files = 51\n"), 3, "max-files");
        expectError(src("include = [unclosed\n"), 3, "include: invalid regular expression");
        expectError(src("exclude = (\n"), 3, "exclude: invalid regular expression");
        expectError("[log]\nlevel = verbose\n" + src(""), 2, "debug, info, warn or error");
        expectError("[log]\nkeep = 21\n" + src(""), 2, "keep");
        expectError("[log]\nmax-size = 10\n" + src(""), 2, "max-size");
        expectError("[source:app]\npath = logs/{a,b.log\n", 2, "invalid glob");
    }

    @Test
    public void allProblemsAreReportedSortedByLine() {
        ConfigException e = Assert.throwsType(ConfigException.class, () -> parse(String.join("\n",
                "[source:app]",
                "path = a",
                "lines = many",
                "[server]",
                "port = -1",
                "nonsense = 1")));
        Assert.eq(3, e.problems().size(), e.getMessage());
        Assert.eq(3, e.problems().get(0).line());
        Assert.eq(5, e.problems().get(1).line());
        Assert.eq(6, e.problems().get(2).line());
        String[] lines = e.getMessage().split(System.lineSeparator());
        Assert.eq(3, lines.length);
        Assert.isTrue(lines[0].startsWith(file + ":3: lines:"), lines[0]);
    }

    @Test
    public void tooManySources() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 101; i++) {
            sb.append("[source:s").append(i).append("]\npath = s.log\n");
        }
        expectError(sb.toString(), 201, "too many sources");
        // exactly 100 is fine
        String hundred = sb.substring(0, sb.indexOf("[source:s101]"));
        try {
            Assert.eq(100, parse(hundred).sources().size());
        } catch (ConfigException ex) {
            Assert.fail("100 sources must be accepted: " + ex.getMessage());
        }
    }

    @Test
    public void loadReadsFilesStrictly() throws Exception {
        Path conf = Temp.file(dir, "real.conf", "\uFEFF[source:app]\r\npath = app.log\r\n");
        Config c = ConfigParser.load(conf);
        Assert.eq("app.log", c.sources().get(0).path());
        Assert.eq(dir, c.sources().get(0).baseDir());

        ConfigException missing = Assert.throwsType(ConfigException.class,
                () -> ConfigParser.load(dir.resolve("nope.conf")));
        Assert.contains(missing.getMessage(), "nope.conf: file not found");

        Path latin1 = Temp.file(dir, "latin1.conf", new byte[] {'[', 's', 'o', 'u', 'r', 'c', 'e', ':', 'a', ']', '\n',
                'p', 'a', 't', 'h', '=', (byte) 0xE9, '\n'});
        ConfigException bad = Assert.throwsType(ConfigException.class, () -> ConfigParser.load(latin1));
        Assert.contains(bad.getMessage(), "not valid UTF-8");

        ConfigException isDir = Assert.throwsType(ConfigException.class, () -> ConfigParser.load(dir));
        Assert.contains(isDir.getMessage(), "not a regular file");
    }
}
