// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.AlarmClock;

import java.util.ArrayList;
import java.util.List;

/**
 * What other apps ask of the clock (android.provider.AlarmClock): they set an alarm or a timer, or stop one.  Where they want
 * no screen, the engine says it to this receiver (Alarms.asked), and no window opens; else to ClockAskedActivity.
 */
public final class Asked extends BroadcastReceiver {
    private final Context mContext;

    public Asked() {
        this(null);
    }

    Asked(Context context) {
        mContext = context;
    }

    @Override public void onReceive(Context context, Intent intent) {
        new Asked(context).take(intent);
    }

    void take(Intent intent) {
        String action = String.valueOf(intent.getAction());
        if (action.equals(AlarmClock.ACTION_SET_ALARM)) alarm(intent);
        else if (action.equals(AlarmClock.ACTION_SET_TIMER)) timer(intent);
        else if (action.equals(AlarmClock.ACTION_DISMISS_ALARM)) dismiss(intent);
        else if (action.equals(AlarmClock.ACTION_DISMISS_TIMER) && ringing() && RingService.sThis.alarms.isEmpty()) RingService.sThis.end();
        else if (action.equals(AlarmClock.ACTION_SNOOZE_ALARM) && ringing() && !RingService.sThis.alarms.isEmpty()) RingService.sThis.snooze();
    }

    private static boolean ringing() {
        return RingService.sThis != null;
    }

    private void open(int tab, boolean anew) {
        mContext.startActivity(new Intent(mContext, ClockActivity.class).putExtra(ClockActivity.TAB, tab).putExtra(ClockActivity.ANEW, anew).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void alarm(Intent intent) {
        int hour = intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1), minute = intent.getIntExtra(AlarmClock.EXTRA_MINUTES, 0);
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {  // (no time was named: the person chooses it)
            open(ClockActivity.ALARMS, true);
            return;
        }
        String name = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE), sound = intent.getStringExtra(AlarmClock.EXTRA_RINGTONE);
        if (name == null) name = "";
        if (AlarmClock.VALUE_RINGTONE_SILENT.equals(sound)) sound = "";
        int days = 0;
        ArrayList<Integer> named = intent.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS);
        if (named != null) for (int day : named) if (day >= 1 && day <= 7) days |= 1 << (day + 5) % 7;  // (Calendar.SUNDAY is 1)
        List<Kept.Alarm> all = Kept.alarms(mContext);
        Kept.Alarm alarm = null;
        for (Kept.Alarm a : all) if (a.hour == hour && a.minute == minute && a.days == days && a.name.equals(name)) alarm = a;
        if (alarm == null) {
            alarm = new Kept.Alarm();
            alarm.id = Kept.number(mContext);
            alarm.hour = hour;
            alarm.minute = minute;
            alarm.days = days;
            alarm.name = name;
            alarm.sound = sound;
            all.add(alarm);
        }
        alarm.set(true);
        long at = alarm.at;
        Kept.saveAlarms(mContext, all);
        Rings.plan(mContext);
        System.err.println("clock: an alarm for " + Rings.hour(mContext, at));
        if (intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false)) return;
        android.widget.Toast.makeText(mContext, mContext.getString(R.string.alarm_set, Rings.hour(mContext, at)), android.widget.Toast.LENGTH_LONG).show();
        open(ClockActivity.ALARMS, false);
    }

    private void timer(Intent intent) {
        int seconds = intent.getIntExtra(AlarmClock.EXTRA_LENGTH, 0);
        if (seconds < 1 || seconds > 86400) {  // (what the documents allow)
            open(ClockActivity.TIMERS, true);
            return;
        }
        String name = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE);
        boolean unseen = intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false);
        List<Kept.Timer> all = Kept.timers(mContext);
        Kept.Timer timer = new Kept.Timer();
        timer.id = Kept.number(mContext);
        timer.length = timer.left = seconds * 1000L;
        timer.name = name == null ? "" : name;
        timer.once = unseen;
        timer.go();
        all.add(timer);
        Kept.saveTimers(mContext, all);
        Rings.plan(mContext);
        if (!unseen) open(ClockActivity.TIMERS, false);
    }

    /** Which one: all, the next, one with this name or this time.  Where nothing is said, the one that rings, or the person chooses. */
    private void dismiss(Intent intent) {
        String how = intent.getStringExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE), name = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE);
        if (how == null) {
            if (ringing()) RingService.sThis.end();
            else open(ClockActivity.ALARMS, false);
            return;
        }
        List<Kept.Alarm> all = Kept.alarms(mContext);
        long next = Long.MAX_VALUE;
        for (Kept.Alarm a : all) if (a.on) next = Math.min(next, a.due());
        int hour = intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1), minute = intent.getIntExtra(AlarmClock.EXTRA_MINUTES, 0);
        if (intent.hasExtra(AlarmClock.EXTRA_IS_PM) && hour >= 0) hour = hour % 12 + (intent.getBooleanExtra(AlarmClock.EXTRA_IS_PM, false) ? 12 : 0);
        for (Kept.Alarm a : all) {
            boolean meant = switch (how) {
                case AlarmClock.ALARM_SEARCH_MODE_ALL -> true;
                case AlarmClock.ALARM_SEARCH_MODE_NEXT -> a.on && a.due() == next;
                case AlarmClock.ALARM_SEARCH_MODE_LABEL -> name != null && a.name.contains(name);
                case AlarmClock.ALARM_SEARCH_MODE_TIME -> a.hour == hour && a.minute == minute;
                default -> false;
            };
            if (!meant || !a.on) continue;
            if (a.days == 0) {
                a.set(false);
            } else {  // (only this once: the week after it rings again)
                a.snoozed = 0;
                a.at = a.next(a.at, java.time.ZoneId.systemDefault());
            }
        }
        Kept.saveAlarms(mContext, all);
        Rings.plan(mContext);
    }
}
