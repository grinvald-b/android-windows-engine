// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/** What the clock keeps: the alarms, the timers and the cities.  All of it is read and written in the main thread. */
final class Kept {
    /** How long a snoozed alarm is quiet. */
    static final long SNOOZE = 10 * 60000L;

    static final class Alarm {
        int id, hour, minute, days;  // (a bit for each day of the week, from Monday on; none: it rings once)
        boolean on = true;
        String name = "", sound;  // (null: the usual sound, "": none)
        long at, snoozed;  // when it rings next, and until when it is quiet (0: it is not snoozed)

        long due() {
            return snoozed != 0 ? snoozed : at;
        }

        /** From now on it counts anew. */
        void set(boolean on) {
            this.on = on;
            snoozed = 0;
            at = on ? next(System.currentTimeMillis(), ZoneId.systemDefault()) : 0;
        }

        long next(long after, ZoneId zone) {
            ZonedDateTime now = Instant.ofEpochMilli(after).atZone(zone);
            for (int i = 0; i < 9; i++) {  // (more than a week: today's may be over, and in a night of summer time there may be a gap)
                ZonedDateTime then = now.toLocalDate().plusDays(i).atTime(LocalTime.of(hour, minute)).atZone(zone);
                if (then.toInstant().toEpochMilli() > after && (days == 0 || (days & bit(then.getDayOfWeek())) != 0)) return then.toInstant().toEpochMilli();
            }
            throw new IllegalStateException("no day for an alarm with the days " + days);
        }
    }

    static final class Timer {
        int id;
        long length, ends, left;  // (ends 0: it does not run, and `left` is what is left)
        String name = "";
        boolean once;  // another app made it, and it goes when it has rung

        long left(long now) {
            return ends == 0 ? left : Math.max(0, ends - now);
        }

        void go() {
            ends = System.currentTimeMillis() + left;
        }

        void hold() {
            left = left(System.currentTimeMillis());
            ends = 0;
        }

        void reset() {
            ends = 0;
            left = length;
        }
    }

    static int bit(DayOfWeek day) {
        return 1 << day.getValue() - 1;
    }

    static SharedPreferences all(Context c) {
        return c.getApplicationContext().getSharedPreferences("clock", Context.MODE_PRIVATE);
    }

    /** Numbers are not used twice: a notification may still know the old one. */
    static int number(Context c) {
        int n = all(c).getInt("number", 0) + 1;
        all(c).edit().putInt("number", n).commit();
        return n;
    }

    private static JSONArray read(Context c, String what) {
        String text = all(c).getString(what, "[]");
        try {
            return new JSONArray(text);
        } catch (JSONException e) {
            throw new IllegalStateException("cannot read the " + what + ": " + text, e);
        }
    }

    static List<Alarm> alarms(Context c) {
        List<Alarm> result = new ArrayList<>();
        JSONArray all = read(c, "alarms");
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            Alarm a = new Alarm();
            a.id = o.optInt("id");
            a.hour = o.optInt("hour");
            a.minute = o.optInt("minute");
            a.days = o.optInt("days");
            a.on = o.optBoolean("on");
            a.name = o.optString("name");
            a.sound = o.has("sound") ? o.optString("sound") : null;
            a.at = o.optLong("at");
            a.snoozed = o.optLong("snoozed");
            result.add(a);
        }
        return result;
    }

    static void saveAlarms(Context c, List<Alarm> alarms) {
        alarms.sort((a, b) -> a.hour != b.hour ? a.hour - b.hour : a.minute != b.minute ? a.minute - b.minute : a.id - b.id);
        JSONArray all = new JSONArray();
        try {
            for (Alarm a : alarms) {
                all.put(new JSONObject().put("id", a.id).put("hour", a.hour).put("minute", a.minute).put("days", a.days).put("on", a.on)
                        .put("name", a.name).put("sound", a.sound).put("at", a.at).put("snoozed", a.snoozed));
            }
        } catch (JSONException e) {  // (only for numbers that are none)
            throw new IllegalStateException(e);
        }
        all(c).edit().putString("alarms", all.toString()).commit();
    }

    static List<Timer> timers(Context c) {
        List<Timer> result = new ArrayList<>();
        JSONArray all = read(c, "timers");
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            Timer t = new Timer();
            t.id = o.optInt("id");
            t.length = o.optLong("length");
            t.ends = o.optLong("ends");
            t.left = o.optLong("left");
            t.name = o.optString("name");
            t.once = o.optBoolean("once");
            result.add(t);
        }
        return result;
    }

    static void saveTimers(Context c, List<Timer> timers) {
        JSONArray all = new JSONArray();
        try {
            for (Timer t : timers) {
                all.put(new JSONObject().put("id", t.id).put("length", t.length).put("ends", t.ends).put("left", t.left).put("name", t.name).put("once", t.once));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        all(c).edit().putString("timers", all.toString()).commit();
    }

    private Kept() {}
}
