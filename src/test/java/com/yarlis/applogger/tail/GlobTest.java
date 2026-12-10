/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;

public class GlobTest {

    @Test
    public void detectsGlobs() {
        for (String glob : new String[] {"*.log", "a?.log", "[ab].log", "{a,b}.log", "C:\\logs\\*.log"}) {
            Assert.isTrue(Glob.isGlob(glob), glob);
        }
        for (String literal : new String[] {"app.log", "C:\\Program Files\\x.log", "/var/log/syslog", "a]b}.log", ""}) {
            Assert.isFalse(Glob.isGlob(literal), literal);
        }
        Assert.isFalse(Glob.isGlob(null), "null");
    }

    @Test
    public void splitsBaseDirectoryAndPattern() {
        String[][] table = {
            // pattern, base, relative, depth
            {"/var/log/*.log", "/var/log", "*.log", "1"},
            {"C:\\Program Files\\Tomcat 10\\logs\\catalina.*.log", "C:/Program Files/Tomcat 10/logs", "catalina.*.log", "1"},
            {"*.log", "", "*.log", "1"},
            {"/*.log", "/", "*.log", "1"},
            {"C:\\*.log", "C:/", "*.log", "1"},
            {"logs/**/app.log", "logs", "**/app.log", "8"},
            {"a/b{c,d}/x.log", "a", "b{c,d}/x.log", "8"},
            {"logs/[ab]/x/*.log", "logs", "[ab]/x/*.log", "3"},
            {"logs\\sub/*.log", "logs/sub", "*.log", "1"},
            {"\\\\server\\share\\logs\\*.log", "//server/share/logs", "*.log", "1"},
            {"a/*/b/*/c/*/d/*/e/*/f.log", "a", "*/b/*/c/*/d/*/e/*/f.log", "8"},
        };
        for (String[] row : table) {
            Glob g = Glob.compile(row[0], false);
            Assert.eq(row[1], g.base(), "base of " + row[0]);
            Assert.eq(row[2], g.relative(), "relative of " + row[0]);
            Assert.eq(Integer.parseInt(row[3]), g.depth(), "depth of " + row[0]);
        }
    }

    @Test
    public void matchesTable() {
        Object[][] table = {
            // relative pattern, candidate, expected
            {"*.log", "a.log", true},
            {"*.log", ".log", true},
            {"*.log", "dir/a.log", false},
            {"*.log", "a.log.1", false},
            {"*.log", "a.txt", false},
            {"?.log", "a.log", true},
            {"?.log", "ab.log", false},
            {"?.log", ".log", false},
            {"a?c", "a/c", false},
            {"**/*.log", "a.log", true},
            {"**/*.log", "x/a.log", true},
            {"**/*.log", "x/y/z/a.log", true},
            {"x/**/b.log", "x/b.log", true},
            {"x/**/b.log", "x/m/b.log", true},
            {"x/**/b.log", "x/m/n/b.log", true},
            {"x/**/b.log", "xb.log", false},
            {"x/**", "x/a", true},
            {"x/**", "x/a/b", true},
            {"**", "anything/at/all", true},
            {"[abc].log", "a.log", true},
            {"[abc].log", "d.log", false},
            {"[a-c].log", "b.log", true},
            {"[a-c].log", "d.log", false},
            {"[!a].log", "b.log", true},
            {"[!a].log", "a.log", false},
            {"[^a].log", "a.log", false},
            {"[^a]", "/", false},
            {"[]a].log", "].log", true},
            {"[a-].log", "-.log", true},
            {"[.log", "[.log", true},
            {"{app,web}.log", "app.log", true},
            {"{app,web}.log", "web.log", true},
            {"{app,web}.log", "db.log", false},
            {"{app,web}-*.log", "web-2026.log", true},
            {"{a,{b,c}}.log", "c.log", true},
            {"{,x}a.log", "a.log", true},
            {"{logs,old/logs}/*.log", "old/logs/a.log", true},
            {"catalina.*.log", "catalina.2026-12-09.log", true},
            {"catalina.*.log", "catalinaX2026Ylog", false},
            {"a+b(1)^$|.log", "a+b(1)^$|.log", true},
            {"a,b}.log", "a,b}.log", true},
            {"app-[0-9][0-9].log", "app-07.log", true},
            {"app-[0-9][0-9].log", "app-7.log", false},
        };
        for (Object[] row : table) {
            Glob g = Glob.compile("base/" + row[0], false);
            Assert.eq(row[2], g.matches((String) row[1]), "'" + row[0] + "' vs '" + row[1] + "' (regex "
                    + g.regex().pattern() + ")");
        }
    }

    @Test
    public void bothSeparatorsWork() {
        Glob forward = Glob.compile("logs/sub/*/x.log", false);
        Glob backward = Glob.compile("logs\\sub\\*\\x.log", false);
        Assert.eq(forward.regex().pattern(), backward.regex().pattern());
        Assert.eq(forward.base(), backward.base());
        Assert.isTrue(backward.matches("dir/x.log"), "matches with /");
    }

    @Test
    public void caseRules() {
        Assert.isTrue(Glob.compile("x/*.LOG", true).matches("App.log"), "insensitive");
        Assert.isTrue(Glob.compile("x/ÄPP*.log", true).matches("äpp1.log"), "unicode insensitive");
        Assert.isFalse(Glob.compile("x/*.LOG", false).matches("App.log"), "sensitive");
        Assert.isTrue(Glob.compile("x/[A-C].log", true).matches("b.log"), "class insensitive");
    }

    @Test
    public void rejectsMalformedPatterns() {
        Assert.throwsType(IllegalArgumentException.class, () -> Glob.compile("logs/{a,b.log", false));
        Assert.throwsType(IllegalArgumentException.class, () -> Glob.compile("logs/{a,{b}.log", false));
        Assert.throwsType(IllegalArgumentException.class, () -> Glob.compile("logs/", false));
        Assert.throwsType(IllegalArgumentException.class, () -> Glob.compile("", false));
        Assert.throwsType(IllegalArgumentException.class, () -> Glob.compile(null, false));
    }
}
