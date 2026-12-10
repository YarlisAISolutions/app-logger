/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.config;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;

import java.time.Duration;

public class ValuesTest {

    @Test
    public void parsesDurations() {
        Assert.eq(Duration.ofMillis(500), Values.parseDuration("500ms"));
        Assert.eq(Duration.ofSeconds(30), Values.parseDuration("30s"));
        Assert.eq(Duration.ofSeconds(45), Values.parseDuration("45"));
        Assert.eq(Duration.ofMinutes(2), Values.parseDuration("2m"));
        Assert.eq(Duration.ofHours(1), Values.parseDuration("1h"));
        Assert.eq(Duration.ofDays(1), Values.parseDuration("1d"));
        Assert.eq(Duration.ofMinutes(5), Values.parseDuration(" 5 M "));
        Assert.eq(Duration.ofMillis(250), Values.parseDuration("250MS"));
        Assert.eq(Duration.ZERO, Values.parseDuration("0"));
    }

    @Test
    public void rejectsBadDurations() {
        for (String bad : new String[] {"", "m", "1.5s", "-1s", "2 minutes", "1w", "1h30m", "ms5", "1e3"}) {
            Assert.throwsType(IllegalArgumentException.class, () -> Values.parseDuration(bad));
        }
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseDuration(null));
    }

    @Test
    public void intervalBounds() {
        Assert.eq(Duration.ofMillis(200), Values.parseInterval("200ms"));
        Assert.eq(Duration.ofHours(24), Values.parseInterval("24h"));
        Assert.eq(Duration.ofHours(24), Values.parseInterval("1d"));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInterval("199ms"));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInterval("0"));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInterval("25h"));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInterval("2d"));
    }

    @Test
    public void parsesSizes() {
        Assert.eq(4096L, Values.parseSize("4096"));
        Assert.eq(10L, Values.parseSize("10B"));
        Assert.eq(4096L, Values.parseSize("4KB"));
        Assert.eq(4096L, Values.parseSize("4kb"));
        Assert.eq(16L * 1024 * 1024, Values.parseSize("16MB"));
        Assert.eq(16L * 1024 * 1024, Values.parseSize("16 mb"));
        Assert.eq(2L * 1024 * 1024 * 1024, Values.parseSize("2GB"));
        for (String bad : new String[] {"", "MB", "1.5MB", "-1", "16M", "16 megabytes", "1TB"}) {
            Assert.throwsType(IllegalArgumentException.class, () -> Values.parseSize(bad));
        }
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseSize("999999999999999GB"));
    }

    @Test
    public void parsesBooleans() {
        for (String yes : new String[] {"true", "TRUE", "yes", "Yes", "on", "1", " true "}) {
            Assert.isTrue(Values.parseBool(yes), yes);
        }
        for (String no : new String[] {"false", "False", "no", "OFF", "0"}) {
            Assert.isFalse(Values.parseBool(no), no);
        }
        for (String bad : new String[] {"", "y", "n", "2", "enabled"}) {
            Assert.throwsType(IllegalArgumentException.class, () -> Values.parseBool(bad));
        }
    }

    @Test
    public void parsesBoundedIntegers() {
        Assert.eq(5, Values.parseInt("5", 1, 10));
        Assert.eq(1, Values.parseInt(" 1 ", 1, 10));
        Assert.eq(10, Values.parseInt("+10", 1, 10));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInt("0", 1, 10));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInt("11", 1, 10));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInt("ten", 1, 10));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInt("1.0", 1, 10));
        Assert.throwsType(IllegalArgumentException.class, () -> Values.parseInt("99999999999", 1, 10));
    }

    @Test
    public void formats() {
        Assert.eq("500ms", Values.formatDuration(Duration.ofMillis(500)));
        Assert.eq("2m", Values.formatDuration(Duration.ofMinutes(2)));
        Assert.eq("90m", Values.formatDuration(Duration.ofMinutes(90)));
        Assert.eq("61s", Values.formatDuration(Duration.ofSeconds(61)));
        Assert.eq("2h", Values.formatDuration(Duration.ofHours(2)));
        for (Duration d : new Duration[] {Duration.ofMillis(1500), Duration.ofMinutes(90), Duration.ofHours(25)}) {
            Assert.eq(d, Values.parseDuration(Values.formatDuration(d)), "round trip " + d);
        }
        Assert.eq("1d", Values.formatDuration(Duration.ofDays(1)));
        Assert.eq("0s", Values.formatDuration(Duration.ZERO));
        Assert.eq("512 B", Values.formatSize(512));
        Assert.eq("1.5 KB", Values.formatSize(1536));
        Assert.eq("16.0 MB", Values.formatSize(16L * 1024 * 1024));
    }

    @Test
    public void matchParsing() {
        Assert.eq(Match.NEWEST, Match.parse("newest"));
        Assert.eq(Match.ALL, Match.parse(" ALL "));
        Assert.throwsType(IllegalArgumentException.class, () -> Match.parse("latest"));
        Assert.eq("all", Match.ALL.id());
    }
}
