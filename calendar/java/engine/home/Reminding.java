// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.CalendarContract;

/**
 * Tells the person of an event in its time, also when no window is open: an alarm for the next one always waits.  Where
 * Android keeps the events there is another one, and it says so too (EVENT_REMINDER).  Whoever is first tells of it, once.
 */
public final class Reminding extends BroadcastReceiver {
    private static final String CHANNEL = "events", TOLD = "told";
    private static final long DAY = 86400000L, AHEAD = 40 * DAY, AGAIN = 30 * DAY;  // (a reminder may be a week or two before its event)

    @Override public void onReceive(Context context, Intent intent) {
        PendingResult result = goAsync();
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                look(app);
            } catch (RuntimeException e) {
                android.util.Log.e("Calendar", "cannot look for reminders", e);
            } finally {
                result.finish();
            }
        }, "reminders").start();
    }

    /** Tells what is due since the last look, and waits for the next. */
    static synchronized void look(Context context) {
        SharedPreferences kept = context.getSharedPreferences("reminders", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis(), told = Math.min(now, kept.getLong(TOLD, now)), next = now + AGAIN;
        for (Events.Line line : Events.between(context.getContentResolver(), now - DAY, now + AHEAD)) {
            if (!line.reminds) continue;
            // A whole day begins here at the midnight of this place.
            long begin = line.allDay ? Events.time(line.first(), false) : line.begin, end = line.allDay ? Events.time(line.last().plusDays(1), false) : line.end;
            for (int minutes : Events.reminders(context.getContentResolver(), line.event)) {
                long at = begin - minutes * 60000L;
                if (at > now) next = Math.min(next, at);
                else if (at > told && Math.max(end, begin + 60000) > now) tell(context, line);  // (not of what is over: the computer was off)
            }
        }
        kept.edit().putLong(TOLD, now).commit();
        PendingIntent again = PendingIntent.getBroadcast(context, 0, new Intent(context, Reminding.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        context.getSystemService(AlarmManager.class).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, again);
    }

    private static void tell(Context context, Events.Line line) {
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        notices.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.reminders), NotificationManager.IMPORTANCE_HIGH));
        Intent open = new Intent(context, EventActivity.class).setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, line.event))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, line.begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, line.end);
        String title = line.title.isEmpty() ? context.getString(R.string.no_title) : line.title;
        notices.notify(Long.hashCode(line.event * 31 + line.begin), new Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.calendar_sign).setContentTitle(title)
                .setContentText(Events.hours(context, line) + (line.place.isEmpty() ? "" : " · " + line.place)).setCategory(Notification.CATEGORY_EVENT).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, Long.hashCode(line.event), open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
    }
}
