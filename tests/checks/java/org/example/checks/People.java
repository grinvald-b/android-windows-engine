// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** People and appointments, which all apps of a phone share.  Without the permission of the person nobody sees them. */
final class People {
    static void begin(Activity activity) {
        new Thread(() -> {
            say("contacts", () -> contacts(activity.getContentResolver()));
            say("calendar", () -> calendar(activity.getContentResolver()));
            System.err.println("PEOPLE that is all");
            System.err.flush();
        }, "people").start();
    }

    /** An event that begins in a minute and says so: the calendar has to tell of it, although nobody opened it. */
    static void reminds(Activity activity) {
        new Thread(() -> {
            say("reminds", () -> {
                ContentResolver all = activity.getContentResolver();
                long calendar;
                try (Cursor c = all.query(CalendarContract.Calendars.CONTENT_URI, new String[] {CalendarContract.Calendars._ID}, null, null, null)) {
                    if (c == null || !c.moveToFirst()) return "there is no calendar";
                    calendar = c.getLong(0);
                }
                ContentValues event = new ContentValues();
                event.put(CalendarContract.Events.CALENDAR_ID, calendar);
                event.put(CalendarContract.Events.TITLE, "עוד רגע");
                event.put(CalendarContract.Events.DTSTART, System.currentTimeMillis() + 60_000);
                event.put(CalendarContract.Events.DTEND, System.currentTimeMillis() + 3_600_000);
                event.put(CalendarContract.Events.EVENT_TIMEZONE, "Asia/Jerusalem");
                Uri made = all.insert(CalendarContract.Events.CONTENT_URI, event);
                ContentValues reminder = new ContentValues();
                reminder.put(CalendarContract.Reminders.EVENT_ID, ContentUris.parseId(made));
                reminder.put(CalendarContract.Reminders.MINUTES, 0);
                reminder.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
                if (all.insert(CalendarContract.Reminders.CONTENT_URI, reminder) == null) return "no";
                new java.io.File(activity.getFilesDir(), "written.txt").createNewFile();
                return "written";
            });
        }, "reminds").start();
    }

    /** Each right alone: an app may see and not change, or put something in and not see. */
    static void rights(Activity activity) {
        new Thread(() -> {
            ContentResolver all = activity.getContentResolver();
            // (Before anything else is asked of that provider: Android then has another way to ask.)
            say("the kind of contacts", () -> {
                long since = android.os.SystemClock.elapsedRealtime();
                String kind = all.getType(ContactsContract.Contacts.CONTENT_URI);
                return kind + (android.os.SystemClock.elapsedRealtime() - since < 15_000 ? " soon" : " late");
            });
            say("sees contacts", () -> numbers(all, Phone.CONTENT_URI).isEmpty() ? "none" : "some");
            say("adds a contact", () -> {
                ContentValues one = new ContentValues();
                one.putNull(ContactsContract.RawContacts.ACCOUNT_TYPE);
                one.putNull(ContactsContract.RawContacts.ACCOUNT_NAME);
                Uri made = all.insert(ContactsContract.RawContacts.CONTENT_URI, one);
                return made == null ? "no" : "added, and taken away " + all.delete(made, null, null);
            });
            say("changes contacts", () -> {
                ContentValues star = new ContentValues();
                star.put(ContactsContract.Contacts.STARRED, 0);
                return all.update(ContactsContract.Contacts.CONTENT_URI, star, ContactsContract.Contacts._ID + "=-5", null) + " changed";
            });
            say("sees calendars", () -> {
                try (Cursor c = all.query(CalendarContract.Events.CONTENT_URI, new String[] {CalendarContract.Events._ID}, null, null, null)) {
                    return c != null && c.getCount() > 0 ? "some" : "none";
                }
            });
            say("changes events", () -> {
                ContentValues title = new ContentValues();
                title.put(CalendarContract.Events.TITLE, "changed");
                return all.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, 999_999), title, null, null) + " changed";
            });
            say("deletes events", () -> all.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, 999_999), null, null) + " deleted");
            // (Its manifest says that it wants the permission of this service, as the other app's does.)
            say("reaches a button of another app", () -> {
                java.util.concurrent.CompletableFuture<String> got = new java.util.concurrent.CompletableFuture<>();
                android.content.ServiceConnection side = new android.content.ServiceConnection() {
                    @Override public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {
                        got.complete("yes");
                    }

                    @Override public void onServiceDisconnected(android.content.ComponentName name) {}
                };
                android.content.ComponentName lamp = new android.content.ComponentName(
                        "org.example.checks", "org.example.checks.Lamp");
                android.content.pm.ServiceInfo info = activity.getPackageManager().getServiceInfo(lamp, 0);
                String required = "android.permission.BIND_QUICK_SETTINGS_TILE";
                android.content.pm.PackageManager pm = activity.getPackageManager();
                if (pm.checkPermission(required, "engine.home") != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    return "panel missing tile permission";
                if (pm.checkPermission("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", "engine.home")
                        != android.content.pm.PackageManager.PERMISSION_DENIED)
                    return "panel granted notification listener permission";
                if (!info.exported || !info.enabled || !required.equals(info.permission)
                        || activity.checkSelfPermission(required) != android.content.pm.PackageManager.PERMISSION_DENIED)
                    return "invalid fixture";
                try {
                    if (!activity.bindService(new android.content.Intent("android.service.quicksettings.action.QS_TILE")
                            .setComponent(lamp), side, android.content.Context.BIND_AUTO_CREATE)) return "denied";
                } catch (SecurityException denied) {
                    return "denied";
                }
                // A successful bind without a callback is a timeout, not evidence of isolation.
                try {
                    return got.get(6, java.util.concurrent.TimeUnit.SECONDS);
                } finally {
                    activity.unbindService(side);
                }
            });
            System.err.println("PEOPLE that is all");
            System.err.flush();
        }, "rights").start();
    }

    /** What another calendar than the phone's own hears when it is time. */
    public static final class Reminded extends android.content.BroadcastReceiver {
        @Override public void onReceive(android.content.Context context, android.content.Intent intent) {
            android.content.Context app = context.getApplicationContext();
            try (java.io.FileWriter out = new java.io.FileWriter(new java.io.File(app.getFilesDir(), "reminded.txt"), true)) {  // (tests/reminded.ps1 counts)
                out.write(intent.getData().getLastPathSegment() + "\n");
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
            new Thread(() -> say("reminded", () -> {
                try (Cursor c = app.getContentResolver().query(CalendarContract.CalendarAlerts.CONTENT_URI, new String[] {CalendarContract.CalendarAlerts.TITLE},
                        CalendarContract.CalendarAlerts.ALARM_TIME + "=?", new String[] {intent.getData().getLastPathSegment()}, null)) {
                    return c != null && c.moveToFirst() ? c.getString(0) : "of nothing";
                }
            }), "reminded").start();
        }
    }

    static final int PICKED = 81;

    /** The person chooses one phone of theirs for this app, which may not see the others. */
    static void pick(Activity activity) {
        activity.startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE), PICKED);
    }

    static void picked(Activity activity, int code, android.content.Intent data) {
        new Thread(() -> {
            Uri one = data == null ? null : data.getData();
            say("picked", () -> code + " " + (one == null ? "nobody" : numbers(activity.getContentResolver(), one)));
            say("the others", () -> numbers(activity.getContentResolver(), Phone.CONTENT_URI));
            say("the next one", () -> numbers(activity.getContentResolver(), ContentUris.withAppendedId(Phone.CONTENT_URI, ContentUris.parseId(one) + 1)));
            say("writing", () -> "changed " + activity.getContentResolver().delete(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, ContentUris.parseId(one)), null, null));
        }, "picked").start();
    }

    private interface Work {
        String run() throws Exception;
    }

    private static void say(String what, Work work) {
        String said;
        try {
            said = work.run();
        } catch (SecurityException e) {
            said = "not allowed";
        } catch (Exception e) {
            e.printStackTrace();
            said = "failed: " + e;
        }
        System.err.println("PEOPLE " + what + ": " + said);
        System.err.flush();
    }

    private static String numbers(ContentResolver all, Uri where) {
        StringBuilder found = new StringBuilder();
        try (Cursor c = all.query(where, new String[] {Phone.DISPLAY_NAME, Phone.NUMBER}, null, null, Phone.DISPLAY_NAME)) {
            if (c == null) return "nobody keeps them";
            while (c.moveToNext()) found.append(c.getString(0)).append(' ').append(c.getString(1)).append(' ');
        }
        return found.toString().trim();
    }

    private static String contacts(ContentResolver all) throws Exception {
        String before = numbers(all, Phone.CONTENT_URI);
        if (before.startsWith("nobody") || !before.isEmpty()) return "there " + before;
        CountDownLatch heard = new CountDownLatch(1);
        ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean self) {
                heard.countDown();
            }
        };
        all.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, observer);
        ArrayList<ContentProviderOperation> one = new ArrayList<>();
        one.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null).withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build());
        one.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, "דנה לוי").build());
        one.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER, "050-0000000")
                .withValue(Phone.TYPE, Phone.TYPE_MOBILE).build());
        all.applyBatch(ContactsContract.AUTHORITY, one);
        boolean told = heard.await(10, TimeUnit.SECONDS);
        all.unregisterContentObserver(observer);
        String who = "";
        try (Cursor c = all.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, "0500000000"),
                new String[] {ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c.moveToFirst()) who = c.getString(0);
        }
        return "new " + numbers(all, Phone.CONTENT_URI) + ", by the name " + numbers(all, Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, "לוי"))
                + ", by the number " + who + ", told " + told;
    }

    private static String calendar(ContentResolver all) {
        long begin = 1893456000000L;  // the first day of 2030
        Uri span = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("" + begin).appendPath("" + (begin + 15 * 86400000L)).build();
        String before = instances(all, span);
        if (before.startsWith("nobody") || !before.isEmpty()) return "there " + before;
        ContentValues calendar = new ContentValues();
        calendar.put(CalendarContract.Calendars.ACCOUNT_NAME, "here");
        calendar.put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL);
        calendar.put(CalendarContract.Calendars.NAME, "mine");
        calendar.put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, "שלי");
        calendar.put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER);
        calendar.put(CalendarContract.Calendars.OWNER_ACCOUNT, "here");
        calendar.put(CalendarContract.Calendars.VISIBLE, 1);
        calendar.put(CalendarContract.Calendars.SYNC_EVENTS, 1);
        Uri made = all.insert(CalendarContract.Calendars.CONTENT_URI.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, "here")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build(), calendar);
        ContentValues event = new ContentValues();
        event.put(CalendarContract.Events.CALENDAR_ID, ContentUris.parseId(made));
        event.put(CalendarContract.Events.TITLE, "חוג");
        event.put(CalendarContract.Events.DTSTART, begin + 36000000L);
        event.put(CalendarContract.Events.DURATION, "PT1H");
        event.put(CalendarContract.Events.RRULE, "FREQ=WEEKLY;COUNT=5");
        event.put(CalendarContract.Events.EVENT_TIMEZONE, "Asia/Jerusalem");
        all.insert(CalendarContract.Events.CONTENT_URI, event);
        return "new " + instances(all, span);
    }

    private static String instances(ContentResolver all, Uri span) {
        StringBuilder found = new StringBuilder();
        try (Cursor c = all.query(span, new String[] {CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN}, null, null, CalendarContract.Instances.BEGIN)) {
            if (c == null) return "nobody keeps them";
            while (c.moveToNext()) found.append(c.getString(0)).append(' ').append((c.getLong(1) - 1893456000000L) / 86400000L).append(' ');
        }
        return found.toString().trim();
    }

    private People() {}
}
