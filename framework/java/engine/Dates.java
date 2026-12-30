// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Events;

/**
 * In the process of Android's keeper of calendars: a phone has a calendar from its first day, which there an account
 * brings, and the app that reminds hears of each change (calendar/java/engine/home/Reminding.java).
 */
final class Dates {
    static final String KEEPER = "com.android.providers.calendar", APP = "engine.calendar";
    private static final String NAME = "phone";
    private static final long REST = 1500;  // one change of an app is told several times
    private static boolean sBegan, sTells, sNames;

    private static boolean here() {
        return Packages.sThis.mPackage.packageName.equals(KEEPER);
    }

    /** Before the first app reads from it, and after the keeper itself is there. */
    static synchronized void begin() {
        if (sBegan || !here()) return;
        long who = android.os.Binder.clearCallingIdentity();  // (this is the work of the keeper itself, whoever asks first)
        try {
            first(android.app.ActivityThread.currentApplication().getContentResolver());
            sBegan = true;
        } finally {
            android.os.Binder.restoreCallingIdentity(who);
        }
    }

    private static void first(ContentResolver all) {
        try (Cursor found = all.query(Calendars.CONTENT_URI, new String[] {Calendars._ID}, null, null, null)) {
            if (found == null || found.getCount() > 0) return;
        }
        ContentValues one = new ContentValues();
        one.put(Calendars.ACCOUNT_NAME, NAME);
        one.put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL);
        one.put(Calendars.OWNER_ACCOUNT, NAME);
        one.put(Calendars.NAME, NAME);
        one.put(Calendars.CALENDAR_DISPLAY_NAME, Installer.hebrew() ? "היומן שלי" : "My calendar");
        one.put(Calendars.CALENDAR_COLOR, 0xFF5B6CF0);
        one.put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER);
        one.put(Calendars.CALENDAR_TIME_ZONE, java.util.TimeZone.getDefault().getID());
        one.put(Calendars.IS_PRIMARY, 1);
        one.put(Calendars.VISIBLE, 1);
        one.put(Calendars.SYNC_EVENTS, 1);
        Uri made = all.insert(syncs(Calendars.CONTENT_URI, NAME), one);
        Main.step("the first calendar is " + made);
    }

    private static Uri syncs(Uri uri, String name) {
        return uri.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true").appendQueryParameter(Calendars.ACCOUNT_NAME, name)
                .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build();
    }

    /**
     * What a server does for its events, for those that have none: Android's provider finds a time that is taken out of a
     * repeating event only by the name that the server gave the event, and without one it loses all the other times.
     */
    private static void name() {
        ContentResolver all = android.app.ActivityThread.currentApplication().getContentResolver();
        try (Cursor c = all.query(Events.CONTENT_URI, new String[] {Events._ID, Calendars.ACCOUNT_NAME}, Calendars.ACCOUNT_TYPE + "='" + CalendarContract.ACCOUNT_TYPE_LOCAL + "' AND "
                + Events._SYNC_ID + " IS NULL AND " + Events.ORIGINAL_ID + " IS NULL AND (" + Events.RRULE + "<>'' OR " + Events.RDATE + "<>'')", null, null)) {
            while (c != null && c.moveToNext()) {
                ContentValues name = new ContentValues();
                name.put(Events._SYNC_ID, "engine-" + c.getLong(0));
                all.update(ContentUris.withAppendedId(syncs(Events.CONTENT_URI, c.getString(1)), c.getLong(0)), name, null, null);
            }
        }
    }

    /** (Android says this half a minute later, and by then this process may be closed.) */
    static synchronized void changed() {
        if (!here()) return;
        if (!sNames) {
            sNames = true;
            new Thread(() -> {
                synchronized (Dates.class) {
                    sNames = false;
                }
                name();
            }, "names of events").start();
        }
        if (sTells) return;
        sTells = true;
        Main.handler().postDelayed(() -> {
            synchronized (Dates.class) {
                sTells = false;
            }
            tell(new Intent(Intent.ACTION_PROVIDER_CHANGED, CalendarContract.CONTENT_URI));
        }, REST);
    }

    /** All calendars hear it, also those that are closed: so it is on a phone, and only who may read the events. */
    static void tell(Intent intent) {
        if (!here()) return;
        Intent all = new Intent(intent).addFlags(Broadcasts.TO_CLOSED);
        for (String app : Packages.sThis.listeners(all)) {
            if (Permissions.check(app, android.Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED) Door.tell(app, all, null);
        }
    }

    private Dates() {}
}
