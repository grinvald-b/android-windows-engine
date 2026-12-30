// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Instances;
import android.provider.CalendarContract.Reminders;
import android.text.format.DateUtils;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** The appointments that Android's own provider keeps for all apps. */
final class Events {
    static final int NEVER = -1;

    /** One time of an event. */
    static final class Line {
        long event, begin, end;
        String title, place;
        boolean allDay, reminds;
        int color;

        LocalDate first() {
            return day(begin, allDay);
        }

        /** (One that ends at midnight is not of the next day.) */
        LocalDate last() {
            return end <= begin ? first() : day(end - 1, allDay);
        }
    }

    static final class Event {
        long id = -1, calendar, begin, end;  // the times of the first, if it repeats
        String title = "", place = "", note = "", rule, zone;
        boolean allDay;
        int minutes = NEVER;  // before it begins
    }

    /** A day of a whole-day event is one of UTC, whatever the time zone here. */
    static LocalDate day(long time, boolean allDay) {
        return Instant.ofEpochMilli(time).atZone(allDay ? ZoneOffset.UTC : ZoneId.systemDefault()).toLocalDate();
    }

    static long time(LocalDate day, boolean allDay) {
        return day.atStartOfDay(allDay ? ZoneOffset.UTC : ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    static List<Line> between(ContentResolver all, long from, long to) {
        List<Line> lines = new ArrayList<>();
        Uri.Builder span = Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(span, from);
        ContentUris.appendId(span, to);
        try (Cursor c = all.query(span.build(), new String[] {Instances.EVENT_ID, Instances.BEGIN, Instances.END, Instances.TITLE, Instances.EVENT_LOCATION,
                Instances.ALL_DAY, Instances.DISPLAY_COLOR, Instances.HAS_ALARM}, Instances.VISIBLE + "=1", null, Instances.ALL_DAY + " DESC," + Instances.BEGIN + "," + Instances.TITLE)) {
            while (c != null && c.moveToNext()) {
                Line line = new Line();
                line.event = c.getLong(0);
                line.begin = c.getLong(1);
                line.end = c.getLong(2);
                line.title = words(c, 3);
                line.place = words(c, 4);
                line.allDay = c.getInt(5) != 0;
                line.color = c.getInt(6) | 0xFF000000;
                line.reminds = c.getInt(7) != 0;
                lines.add(line);
            }
        }
        return lines;
    }

    private static String words(Cursor c, int column) {
        String words = c.getString(column);
        return words == null ? "" : words;
    }

    static List<Integer> reminders(ContentResolver all, long event) {
        List<Integer> minutes = new ArrayList<>();
        try (Cursor c = all.query(Reminders.CONTENT_URI, new String[] {Reminders.MINUTES}, Reminders.EVENT_ID + "=?", new String[] {"" + event}, Reminders.MINUTES)) {
            while (c != null && c.moveToNext()) minutes.add(c.getInt(0) < 0 ? 10 : c.getInt(0));  // (MINUTES_DEFAULT)
        }
        return minutes;
    }

    /** Null: it is not there any more. */
    static Event read(ContentResolver all, long id) {
        Event event = new Event();
        try (Cursor c = all.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), new String[] {CalendarContract.Events.TITLE, CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DESCRIPTION, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.DURATION, CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.RRULE, CalendarContract.Events.EVENT_TIMEZONE, CalendarContract.Events.CALENDAR_ID}, CalendarContract.Events.DELETED + "=0", null, null)) {
            if (c == null || !c.moveToFirst()) return null;
            event.id = id;
            event.title = words(c, 0);
            event.place = words(c, 1);
            event.note = words(c, 2);
            event.begin = c.getLong(3);
            event.end = c.isNull(4) ? event.begin + Ics.span(c.getString(5)) : c.getLong(4);
            event.allDay = c.getInt(6) != 0;
            event.rule = c.getString(7);
            event.zone = c.getString(8);
            event.calendar = c.getLong(9);
        }
        List<Integer> minutes = reminders(all, id);
        if (!minutes.isEmpty()) event.minutes = minutes.get(0);
        return event;
    }

    /** The calendar for what is written here: the first in which the person may write. */
    private static long calendar(Context context) {
        ContentResolver all = context.getContentResolver();
        try (Cursor c = all.query(Calendars.CONTENT_URI, new String[] {Calendars._ID}, Calendars.CALENDAR_ACCESS_LEVEL + ">=" + Calendars.CAL_ACCESS_CONTRIBUTOR, null,
                Calendars.IS_PRIMARY + " DESC," + Calendars._ID)) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        }
        throw new IllegalStateException("there is no calendar");  // (the engine makes the first: engine/Dates.java)
    }

    static Uri save(Context context, Event event) {
        ContentResolver all = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(CalendarContract.Events.TITLE, event.title);
        values.put(CalendarContract.Events.EVENT_LOCATION, event.place);
        values.put(CalendarContract.Events.DESCRIPTION, event.note);
        values.put(CalendarContract.Events.ALL_DAY, event.allDay ? 1 : 0);
        values.put(CalendarContract.Events.DTSTART, event.begin);
        values.put(CalendarContract.Events.EVENT_TIMEZONE, event.allDay ? "UTC" : event.zone == null || event.zone.equals("UTC") ? ZoneId.systemDefault().getId() : event.zone);
        // (The provider wants one of the two: the length of one that repeats, and the end of one that does not.)
        boolean repeats = event.rule != null && !event.rule.isEmpty();
        long seconds = (event.end - event.begin) / 1000;
        values.put(CalendarContract.Events.RRULE, repeats ? event.rule : null);
        values.put(CalendarContract.Events.DURATION, !repeats ? null : event.allDay ? "P" + Math.max(1, seconds / 86400) + "D" : "P" + seconds + "S");
        values.put(CalendarContract.Events.DTEND, repeats ? null : (Long) event.end);
        Uri uri;
        if (event.id < 0) {
            values.put(CalendarContract.Events.CALENDAR_ID, calendar(context));
            uri = all.insert(CalendarContract.Events.CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("not kept");
            event.id = ContentUris.parseId(uri);
        } else {
            uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.id);
            if (all.update(uri, values, null, null) == 0) throw new IllegalStateException(context.getString(R.string.event_gone));
            all.delete(Reminders.CONTENT_URI, Reminders.EVENT_ID + "=?", new String[] {"" + event.id});
        }
        if (event.minutes != NEVER) {
            ContentValues reminder = new ContentValues();
            reminder.put(Reminders.EVENT_ID, event.id);
            reminder.put(Reminders.MINUTES, event.minutes);
            reminder.put(Reminders.METHOD, Reminders.METHOD_ALERT);
            all.insert(Reminders.CONTENT_URI, reminder);
        }
        Reminding.look(context);
        return uri;
    }

    static boolean delete(Context context, long event) {
        boolean gone = context.getContentResolver().delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event), null, null) > 0;
        Reminding.look(context);
        return gone;
    }

    /** Of one that repeats, only the time that began then. */
    static void deleteOne(Context context, long event, long begin) {
        ContentValues values = new ContentValues();
        values.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, begin);
        values.put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED);
        context.getContentResolver().insert(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, event), values);
        Reminding.look(context);
    }

    /** When it is, in words. */
    static String when(Context context, long begin, long end, boolean allDay) {
        int how = DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_WEEKDAY | (allDay ? DateUtils.FORMAT_UTC : DateUtils.FORMAT_SHOW_TIME);
        return DateUtils.formatDateRange(context, new java.util.Formatter(new StringBuilder(), context.getResources().getConfiguration().getLocales().get(0)),
                begin, Math.max(begin, end), how, allDay ? "UTC" : null).toString();
    }

    static String hours(Context context, Line line) {
        if (line.allDay) return context.getString(R.string.all_day);
        return "\u2068" + DateUtils.formatDateRange(context, line.begin, Math.max(line.begin, line.end), DateUtils.FORMAT_SHOW_TIME) + "\u2069";
    }

    private Events() {}
}
