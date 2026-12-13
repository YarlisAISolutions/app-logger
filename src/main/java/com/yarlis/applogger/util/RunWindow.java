/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The hours of the day, on chosen weekdays, during which App Logger runs
 * ({@code applogger run --window 08:00-18:00 --days mon-fri}). Times are local
 * wall-clock times. A window whose end is earlier than its start crosses midnight
 * and belongs to the day it starts on. Immutable and pure: no clock inside.
 */
public final class RunWindow {

    private static final Pattern WINDOW = Pattern.compile("(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})");
    private static final List<String> DAY_NAMES = List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun");

    private final LocalTime start;
    private final LocalTime end;
    private final Set<DayOfWeek> days;

    private RunWindow(LocalTime start, LocalTime end, Set<DayOfWeek> days) {
        this.start = start;
        this.end = end;
        this.days = EnumSet.copyOf(days);
    }

    /**
     * @param window {@code HH:MM-HH:MM} (24-hour clock), e.g. {@code 08:00-18:00} or {@code 22:00-06:00}
     * @param days   {@code null}/blank or {@code daily} for every day; otherwise a comma-separated
     *               list of days and ranges, e.g. {@code mon-fri} or {@code mon,wed,sat-sun}
     * @throws IllegalArgumentException with a complete, user-facing message
     */
    public static RunWindow parse(String window, String days) {
        if (window == null) {
            throw new IllegalArgumentException("a run window is needed, e.g. 08:00-18:00");
        }
        Matcher m = WINDOW.matcher(window.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("invalid run window '" + window
                    + "': use HH:MM-HH:MM on the 24-hour clock, e.g. 08:00-18:00 or 22:00-06:00");
        }
        LocalTime from = time(window, m.group(1), m.group(2));
        LocalTime to = time(window, m.group(3), m.group(4));
        if (from.equals(to)) {
            throw new IllegalArgumentException("invalid run window '" + window
                    + "': start and end are the same; to run all day, leave the window out");
        }
        return new RunWindow(from, to, parseDays(days));
    }

    private static LocalTime time(String window, String hour, String minute) {
        int h = Integer.parseInt(hour);
        int min = Integer.parseInt(minute);
        if (h > 23 || min > 59) {
            throw new IllegalArgumentException("invalid run window '" + window + "': " + hour + ":" + minute
                    + " is not a time of day (00:00 to 23:59)");
        }
        return LocalTime.of(h, min);
    }

    static Set<DayOfWeek> parseDays(String text) {
        if (text == null || text.isBlank()) {
            return EnumSet.allOf(DayOfWeek.class);
        }
        String value = text.trim().toLowerCase(Locale.ROOT);
        if (value.equals("daily") || value.equals("all") || value.equals("every-day")) {
            return EnumSet.allOf(DayOfWeek.class);
        }
        Set<DayOfWeek> result = EnumSet.noneOf(DayOfWeek.class);
        for (String part : value.split(",", -1)) {
            String item = part.trim();
            int dash = item.indexOf('-');
            if (dash < 0) {
                result.add(day(text, item));
                continue;
            }
            DayOfWeek first = day(text, item.substring(0, dash).trim());
            DayOfWeek last = day(text, item.substring(dash + 1).trim());
            DayOfWeek d = first;
            result.add(d);
            while (d != last) {   // wraps: fri-mon is fri, sat, sun, mon
                d = d.plus(1);
                result.add(d);
            }
        }
        return result;
    }

    private static DayOfWeek day(String all, String name) {
        String key = name.length() > 3 ? name.substring(0, 3) : name;
        int index = DAY_NAMES.indexOf(key);
        boolean fullName = index >= 0
                && DayOfWeek.of(index + 1).name().toLowerCase(Locale.ROOT).startsWith(name);
        if (index < 0 || !fullName) {
            throw new IllegalArgumentException("invalid days '" + all + "': '" + name + "' is not a day;"
                    + " use mon, tue, wed, thu, fri, sat, sun, ranges such as mon-fri, or daily");
        }
        return DayOfWeek.of(index + 1);
    }

    public LocalTime start() {
        return start;
    }

    public LocalTime end() {
        return end;
    }

    /** The days a window starts on, Monday first. */
    public List<DayOfWeek> days() {
        return new ArrayList<>(days);
    }

    public boolean everyDay() {
        return days.size() == 7;
    }

    /** Whether the window ends on the day after it starts. */
    public boolean crossesMidnight() {
        return end.isBefore(start);
    }

    /** Whether {@code now} is inside a window (start inclusive, end exclusive). */
    public boolean contains(LocalDateTime now) {
        return endOfCurrent(now) != null;
    }

    /** When the window that contains {@code now} ends, or {@code null} when {@code now} is outside. */
    public LocalDateTime endOfCurrent(LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        LocalTime time = now.toLocalTime();
        if (!crossesMidnight()) {
            boolean inside = days.contains(today.getDayOfWeek()) && !time.isBefore(start) && time.isBefore(end);
            return inside ? today.atTime(end) : null;
        }
        if (time.isBefore(end) && days.contains(today.minusDays(1).getDayOfWeek())) {
            return today.atTime(end);   // the window that started yesterday
        }
        if (!time.isBefore(start) && days.contains(today.getDayOfWeek())) {
            return today.plusDays(1).atTime(end);
        }
        return null;
    }

    /** The first window start strictly after {@code now}. */
    public LocalDateTime nextStart(LocalDateTime now) {
        for (int i = 0; i <= 7; i++) {
            LocalDateTime candidate = now.toLocalDate().plusDays(i).atTime(start);
            if (days.contains(candidate.getDayOfWeek()) && candidate.isAfter(now)) {
                return candidate;
            }
        }
        throw new IllegalStateException("no start day");   // unreachable: days is never empty
    }

    /** {@code HH:MM-HH:MM}, accepted by {@link #parse}. */
    public String window() {
        return String.format(Locale.ROOT, "%02d:%02d-%02d:%02d",
                start.getHour(), start.getMinute(), end.getHour(), end.getMinute());
    }

    /** {@code daily} or a list such as {@code mon-fri} or {@code mon,wed,sat-sun}, accepted by {@link #parse}. */
    public String daysText() {
        if (everyDay()) {
            return "daily";
        }
        StringBuilder sb = new StringBuilder();
        int i = 1;
        while (i <= 7) {
            if (!days.contains(DayOfWeek.of(i))) {
                i++;
                continue;
            }
            int last = i;
            while (last < 7 && days.contains(DayOfWeek.of(last + 1))) {
                last++;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(DAY_NAMES.get(i - 1));
            if (last > i) {
                sb.append(last == i + 1 ? ',' : '-').append(DAY_NAMES.get(last - 1));
            }
            i = last + 1;
        }
        return sb.toString();
    }

    /** For messages: {@code 08:00-18:00 (mon-fri)}. */
    public String describe() {
        return window() + " (" + daysText() + ")" + (crossesMidnight() ? ", ending the next day" : "");
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RunWindow w && start.equals(w.start) && end.equals(w.end) && days.equals(w.days);
    }

    @Override
    public int hashCode() {
        return start.hashCode() * 31 + end.hashCode() + days.hashCode() * 17;
    }

    @Override
    public String toString() {
        return describe();
    }
}
