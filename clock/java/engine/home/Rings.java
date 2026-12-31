// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.text.format.DateFormat;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Waits for the next alarm and the next timer, also when no window is open, and lets them ring. */
public final class Rings extends BroadcastReceiver {
    private static final String ALARM = "engine.clock.ALARM", TIMER = "engine.clock.TIMER", QUIET = "quiet", ZONE = "zone";
    /** What is later than this is not rung any more (the computer was off): the person is told that it was missed. */
    static final long LATE = 10 * 60000L;

    @Override public void onReceive(Context context, Intent intent) {
        look(context, Intent.ACTION_TIME_CHANGED.equals(intent.getAction()));
    }

    /** Rings what is due, and waits for the next.  anew: the clock was set, so "at seven" is another moment now. */
    static void look(Context context, boolean anew) {
        long now = System.currentTimeMillis();
        String zone = ZoneId.systemDefault().getId();
        anew |= !zone.equals(Kept.all(context).getString(ZONE, zone));
        Kept.all(context).edit().putString(ZONE, zone).commit();
        ArrayList<String> rings = new ArrayList<>();
        List<Kept.Alarm> alarms = Kept.alarms(context);
        for (Kept.Alarm a : alarms) {
            if (!a.on) continue;
            if (anew && a.snoozed == 0) a.at = a.next(now, ZoneId.systemDefault());
            long due = a.due();
            if (due > now) continue;
            if (now - due < LATE) rings.add("alarm " + a.id);
            else missed(context, a.id, due);
            a.snoozed = 0;
            a.on = a.days != 0;
            a.at = a.on ? a.next(now, ZoneId.systemDefault()) : 0;
        }
        Kept.saveAlarms(context, alarms);
        List<Kept.Timer> timers = Kept.timers(context);
        for (Kept.Timer t : timers) {
            if (t.ends == 0 || t.ends > now) continue;
            t.left = t.ends = 0;
            rings.add("timer " + t.id);  // (also late: whoever waits for it wants to know)
        }
        Kept.saveTimers(context, timers);
        plan(context);
        if (!rings.isEmpty()) context.startForegroundService(new Intent(context, RingService.class).putStringArrayListExtra(RingService.WHAT, rings));
    }

    /** After every change: sets the two moments that the clock waits for, and shows the timers that run. */
    static void plan(Context context) {
        AlarmManager clock = context.getSystemService(AlarmManager.class);
        long alarm = Long.MAX_VALUE, timer = Long.MAX_VALUE;
        for (Kept.Alarm a : Kept.alarms(context)) if (a.on) alarm = Math.min(alarm, a.due());
        String name = "";
        int run = 0;
        for (Kept.Timer t : Kept.timers(context)) {
            if (t.ends == 0) continue;
            run++;
            if (t.ends < timer) name = t.name;
            timer = Math.min(timer, t.ends);
        }
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, ClockActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent rings = wait(context, ALARM), ends = wait(context, TIMER);
        if (alarm == Long.MAX_VALUE) clock.cancel(rings);
        else clock.setAlarmClock(new AlarmManager.AlarmClockInfo(alarm, open), rings);
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        if (timer == Long.MAX_VALUE) {
            clock.cancel(ends);
            notices.cancel(TIMER, 0);
            return;
        }
        clock.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, timer, ends);
        channel(context);
        notices.notify(TIMER, 0, new Notification.Builder(context, QUIET).setSmallIcon(R.drawable.sand).setContentTitle(name.isEmpty() ? context.getString(R.string.timer) : name)
                .setNumber(run).setWhen(timer).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true).setOngoing(true).setCategory(Notification.CATEGORY_STOPWATCH)
                .setContentIntent(open).build());
    }

    private static PendingIntent wait(Context context, String what) {
        return PendingIntent.getBroadcast(context, 0, new Intent(context, Rings.class).setAction(what), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void channel(Context context) {
        context.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(QUIET, context.getString(R.string.clock), NotificationManager.IMPORTANCE_LOW));
    }

    static void missed(Context context, int id, long when) {
        channel(context);
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, ClockActivity.class), PendingIntent.FLAG_IMMUTABLE);
        context.getSystemService(NotificationManager.class).notify("missed", id, new Notification.Builder(context, QUIET).setSmallIcon(R.drawable.alarm)
                .setContentTitle(context.getString(R.string.missed, hour(context, when))).setWhen(when).setShowWhen(true).setAutoCancel(true).setContentIntent(open).build());
    }

    static String hour(Context context, long when) {
        return DateFormat.getTimeFormat(context).format(new Date(when));
    }
}
