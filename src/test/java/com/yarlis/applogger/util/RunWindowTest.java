/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.List;

public final class RunWindowTest {

    /** 2026-12-14 is a Monday. */
    private static LocalDateTime at(int day, int hour, int minute) {
        return LocalDateTime.of(2026, 12, day, hour, minute);
    }

    @Test
    public void daytimeWindowOnWeekdays() {
        RunWindow w = RunWindow.parse("08:00-18:00", "mon-fri");
        Assert.eq("08:00-18:00", w.window());
        Assert.eq("mon-fri", w.daysText());
        Assert.isFalse(w.crossesMidnight(), "same day");
        Assert.isFalse(w.contains(at(14, 7, 59)), "before the start");
        Assert.isTrue(w.contains(at(14, 8, 0)), "the start is inside");
        Assert.isTrue(w.contains(at(14, 17, 59)), "last minute");
        Assert.isFalse(w.contains(at(14, 18, 0)), "the end is outside");
        Assert.isFalse(w.contains(at(19, 12, 0)), "Saturday");
        Assert.eq(at(14, 18, 0), w.endOfCurrent(at(14, 9, 30)));
        Assert.isNull(w.endOfCurrent(at(14, 19, 0)), "outside");
        Assert.eq(at(14, 8, 0), w.nextStart(at(14, 7, 0)));
        Assert.eq(at(15, 8, 0), w.nextStart(at(14, 8, 0)));
        Assert.eq(at(21, 8, 0), w.nextStart(at(18, 18, 0)));   // Friday evening -> Monday
    }

    @Test
    public void windowAcrossMidnightBelongsToItsStartDay() {
        RunWindow w = RunWindow.parse("22:00-06:00", "fri");
        Assert.isTrue(w.crossesMidnight(), "ends the next day");
        Assert.isTrue(w.contains(at(18, 23, 0)), "Friday night");
        Assert.isTrue(w.contains(at(19, 5, 59)), "Saturday morning still belongs to Friday's window");
        Assert.isFalse(w.contains(at(19, 6, 0)), "ended");
        Assert.isFalse(w.contains(at(19, 23, 0)), "Saturday night is not a start day");
        Assert.isFalse(w.contains(at(18, 5, 0)), "Friday morning would be Thursday's window");
        Assert.eq(at(19, 6, 0), w.endOfCurrent(at(18, 22, 0)));
        Assert.eq(at(19, 6, 0), w.endOfCurrent(at(19, 1, 0)));
        Assert.eq(at(18, 22, 0), w.nextStart(at(14, 0, 0)));
        Assert.contains(w.describe(), "ending the next day");
    }

    @Test
    public void daysSyntax() {
        Assert.eq("daily", RunWindow.parse("00:00-12:00", null).daysText());
        Assert.eq("daily", RunWindow.parse("00:00-12:00", "daily").daysText());
        Assert.eq("daily", RunWindow.parse("00:00-12:00", "mon-sun").daysText());
        Assert.eq("mon,wed,sat,sun", RunWindow.parse("0:00-12:00", "Sat-Sun, Wed,monday").daysText());
        Assert.eq(List.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
                RunWindow.parse("09:00-10:00", "fri-mon").days());
        Assert.eq("mon,fri-sun", RunWindow.parse("09:00-10:00", "fri-mon").daysText());
        RunWindow w = RunWindow.parse("09:05-10:00", "tue,thu");
        Assert.eq(w, RunWindow.parse(w.window(), w.daysText()));
    }

    @Test
    public void invalidInputIsExplained() {
        Assert.contains(Assert.throwsType(IllegalArgumentException.class,
                () -> RunWindow.parse("8-18", null)).getMessage(), "use HH:MM-HH:MM");
        Assert.contains(Assert.throwsType(IllegalArgumentException.class,
                () -> RunWindow.parse("08:00-24:00", null)).getMessage(), "24:00 is not a time of day");
        Assert.contains(Assert.throwsType(IllegalArgumentException.class,
                () -> RunWindow.parse("08:00-08:00", null)).getMessage(), "start and end are the same");
        Assert.contains(Assert.throwsType(IllegalArgumentException.class,
                () -> RunWindow.parse("08:00-09:00", "mon-funday")).getMessage(), "'funday' is not a day");
        Assert.contains(Assert.throwsType(IllegalArgumentException.class,
                () -> RunWindow.parse("08:00-09:00", "mon,,tue")).getMessage(), "is not a day");
    }
}
