// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Files with appointments, as they come by mail and from sites (RFC 5545). */
final class Ics {
    private static final Pattern SPAN = Pattern.compile("([+-]?)P(?:(\\d+)W)?(?:(\\d+)D)?(?:T?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT);

    /** The length of "P1D" or "PT1H" or, as Android itself writes it, "P3600S", in milliseconds. */
    static long span(String text) {
        Matcher m = SPAN.matcher(text == null ? "" : text.trim());
        if (!m.matches()) return 0;
        long seconds = (((number(m, 2) * 7 + number(m, 3)) * 24 + number(m, 4)) * 60 + number(m, 5)) * 60 + number(m, 6);
        return m.group(1).equals("-") ? -seconds * 1000 : seconds * 1000;
    }

    private static long number(Matcher m, int group) {
        return m.group(group) == null ? 0 : Long.parseLong(m.group(group));
    }

    /** The lines of one thing: a name, what is after it ("TZID=...") and the value. */
    private static final class Entry {
        final String name, more, value;

        Entry(String line) {
            int colon = -1;
            boolean quoted = false;
            for (int i = 0; i < line.length() && colon < 0; i++) {
                if (line.charAt(i) == '"') quoted = !quoted;
                else if (line.charAt(i) == ':' && !quoted) colon = i;
            }
            String head = colon < 0 ? line : line.substring(0, colon);
            int semicolon = head.indexOf(';');
            name = (semicolon < 0 ? head : head.substring(0, semicolon)).toUpperCase(Locale.ROOT);
            more = semicolon < 0 ? "" : head.substring(semicolon + 1);
            value = colon < 0 ? "" : line.substring(colon + 1);
        }

        String words() {
            StringBuilder all = new StringBuilder();
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '\\' && i + 1 < value.length()) {
                    char next = value.charAt(++i);
                    all.append(next == 'n' || next == 'N' ? '\n' : next);
                } else {
                    all.append(c);
                }
            }
            return all.toString().trim();
        }

        boolean day() {
            return value.length() == 8;
        }

        ZoneId zone() {
            if (value.endsWith("Z")) return ZoneOffset.UTC;
            Matcher m = Pattern.compile("(?i)TZID=\"?([^\";]+)").matcher(more);
            if (!m.find()) return ZoneId.systemDefault();
            try {
                return ZoneId.of(m.group(1));
            } catch (DateTimeException e) {
                // Programs of Microsoft write the names that Windows has.
                String known = android.icu.util.TimeZone.getIDForWindowsID(m.group(1), null);
                return known == null ? ZoneId.systemDefault() : ZoneId.of(known);
            }
        }

        long time() {
            if (day()) return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
            return LocalDateTime.parse(value.endsWith("Z") ? value.substring(0, value.length() - 1) : value, TIME).atZone(zone()).toInstant().toEpochMilli();
        }
    }

    /** A line may go on in the next, which then begins with a space. */
    private static List<Entry> entries(String text) {
        List<Entry> all = new ArrayList<>();
        for (String line : text.replaceAll("\r?\n[ \t]", "").split("\r?\n")) if (!line.isBlank()) all.add(new Entry(line));
        return all;
    }

    /** Those whose times nobody can read are left out. */
    static List<Events.Event> read(String text) {
        List<Events.Event> all = new ArrayList<>();
        Events.Event event = null;
        long span = 0;
        boolean ends = false, alarm = false;
        for (Entry one : entries(text)) {
            String is = one.name + ":" + one.value.trim().toUpperCase(Locale.ROOT);
            if (is.equals("BEGIN:VEVENT")) {
                event = new Events.Event();
                event.begin = -1;
                span = 0;
                ends = alarm = false;
                continue;
            }
            if (event == null) continue;
            if (is.equals("BEGIN:VALARM")) alarm = true;
            else if (is.equals("END:VALARM")) alarm = false;
            else if (is.equals("END:VEVENT")) {
                if (event.begin >= 0) {
                    if (!ends) event.end = event.begin + (span > 0 ? span : event.allDay ? 86400000L : 0);
                    all.add(event);
                }
                event = null;
            } else {
                try {
                    if (alarm) {
                        if (one.name.equals("TRIGGER") && span(one.value) <= 0 && event.minutes == Events.NEVER && !one.value.endsWith("Z")) event.minutes = (int) Duration.ofMillis(-span(one.value)).toMinutes();
                        continue;
                    }
                    switch (one.name) {
                        case "SUMMARY" -> event.title = one.words();
                        case "LOCATION" -> event.place = one.words();
                        case "DESCRIPTION" -> event.note = one.words();
                        case "RRULE" -> event.rule = one.value.trim();
                        case "DURATION" -> span = span(one.value);
                        case "DTSTART" -> {
                            event.allDay = one.day();
                            event.begin = one.time();
                            event.zone = one.day() || one.value.endsWith("Z") ? null : one.zone().getId();
                        }
                        case "DTEND" -> {
                            event.end = one.time();
                            ends = true;
                        }
                        default -> {}
                    }
                } catch (DateTimeException e) {
                    android.util.Log.w("Calendar", "not a time: " + one.name + " " + one.value);
                }
            }
        }
        return all;
    }

    private Ics() {}
}
