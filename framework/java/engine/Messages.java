// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.os.Parcel;
import android.os.SystemClock;
import android.provider.Settings;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The messages that sites send to apps: a new letter, somebody calls.  As on a phone, Google's services have the one
 * connection for all apps, and an app is opened for what came for it.  All of this is in the process of those services.
 *
 * A message is on the disk before its site hears that it came, and it is deleted when the app has had it.  So none is lost
 * when a program ends or the computer goes off in between; an app may get one twice then, which Google also allows.
 */
final class Messages {
    static final String ACTION = "com.google.android.c2dm.intent.RECEIVE";
    private static final int MOST = 100;  // of one app; with more, Google gives none and says so
    private static final int TRIES = 6;  // (an app that ends each time it gets a message must not be opened for ever)
    private static final long DAY = 86_400_000, LONGEST = 28 * DAY, HELD = 60_000;
    private static final Messages sThis = new Messages();

    private static final class One {
        File file;
        String app, type, key;  // key: a newer one with the same takes its place
        long until;
        Intent intent;
        int tries;
        long next;  // not before
    }

    private final Map<String, List<One>> mWaiting = new HashMap<>();
    private final Set<String> mWorks = new HashSet<>();  // those that have a thread now
    private long mLast, mLooked;
    private boolean mWanted, mSaid;

    private static File folder() {
        return Shell.own("messages");
    }

    private static boolean here() {
        return Guests.SERVICES.equals(Packages.sThis.mPackage.packageName) && Guests.trusted(Installed.get(Guests.SERVICES));
    }

    /** Whether an intent for another app is such a message. */
    static boolean is(Intent intent) {
        return ACTION.equals(intent.getAction()) && here();
    }

    // ---------------------------------------------------------------- on the disk
    /** What did not reach its app before the process ended. */
    static void begin() {
        if (!here()) return;
        File[] files = folder().listFiles();
        if (files != null) {
            java.util.Arrays.sort(files);
            for (File file : files) {
                try {
                    One one = read(file);
                    synchronized (sThis) {
                        sThis.mWaiting.computeIfAbsent(one.app, k -> new ArrayList<>()).add(one);
                        sThis.mLast = Math.max(sThis.mLast, Long.parseLong(file.getName(), 16));
                    }
                } catch (IOException | RuntimeException e) {
                    System.err.println("engine: a message that cannot be read is deleted: " + e);
                    if (!file.delete()) System.err.println("engine: " + file + " stays");
                }
            }
            synchronized (sThis) {
                for (String app : sThis.mWaiting.keySet()) sThis.work(app);
            }
        }
        Thread looks = new Thread(sThis::look, "engine messages");
        looks.setDaemon(true);
        looks.start();
    }

    private static One read(File file) throws IOException {
        byte[] bytes = Files.readAllBytes(file.toPath());
        Parcel in = Parcel.obtain();
        try {
            in.unmarshall(bytes, 0, bytes.length);
            in.setDataPosition(0);
            One one = new One();
            one.file = file;
            one.until = in.readLong();
            one.app = in.readString();
            one.type = in.readString();
            one.key = in.readString();
            one.intent = (Intent) in.readTypedObject(Intent.CREATOR);
            if (one.app == null || one.intent == null) throw new IOException(file + " is not whole");
            return one;
        } finally {
            in.recycle();
        }
    }

    private static void write(One one) throws IOException {
        Parcel out = Parcel.obtain();
        try {
            out.writeLong(one.until);
            out.writeString(one.app);
            out.writeString(one.type);
            out.writeString(one.key);
            out.writeTypedObject(one.intent, 0);
            Durable.write(one.file, out.marshall());
        } finally {
            out.recycle();
        }
    }

    private static void delete(One one) {
        if (!one.file.delete()) System.err.println("engine: " + one.file + " stays");
    }

    /** Takes a message for an app.  When this returns it is on the disk. */
    static void take(String app, Intent intent, String type) {
        One one = new One();
        one.app = app;
        one.type = type;
        one.intent = new Intent(intent);
        long now = System.currentTimeMillis(), sent = now, lasts = LONGEST;
        Bundle more = intent.getExtras();
        if (more != null) {
            one.key = more.getString("collapse_key");
            if (more.get("google.sent_time") instanceof Long when && when > 0) sent = Math.min(now, when < 100_000_000_000L ? when * 1000 : when);  // (seconds, of some)
            if (more.get("google.ttl") instanceof Integer seconds && seconds > 0) lasts = Math.min(LONGEST, seconds * 1000L);
        }
        // (The clock of this computer may be wrong, and a message that has just come has not come too late.)
        one.until = Math.max(sent + lasts, now + HELD);
        synchronized (sThis) {
            List<One> all = sThis.mWaiting.computeIfAbsent(app, k -> new ArrayList<>());
            List<One> gone = new ArrayList<>();
            // (The first one may be on its way to the app now.)
            for (One old : all) if (one.key != null && one.key.equals(old.key) && !(old == all.get(0) && sThis.mWorks.contains(app))) gone.add(old);
            if (all.size() - gone.size() >= MOST) {
                gone = new ArrayList<>(all);
                one.intent.replaceExtras(new Bundle());
                one.intent.putExtra("message_type", "deleted_messages");
                one.key = "deleted_messages";
            }
            one.file = new File(folder(), String.format("%016x", sThis.mLast = Math.max(sThis.mLast + 1, now)));
            try {
                folder().mkdirs();
                write(one);
            } catch (IOException e) {
                // (Better now than never.)
                System.err.println("engine: a message for " + app + " is not kept: " + e);
            }
            all.removeAll(gone);
            for (One old : gone) delete(old);
            all.add(one);
            sThis.work(app);
        }
    }

    // ---------------------------------------------------------------- to the app
    private void work(String app) {
        if (!mWorks.add(app)) return;
        Thread thread = new Thread(() -> give(app), "messages of " + app);
        thread.setDaemon(true);
        thread.start();
    }

    /** One after the other, in the order in which they came. */
    private void give(String app) {
        while (true) {
            One one;
            synchronized (this) {
                List<One> all = mWaiting.get(app);
                if (all == null || all.isEmpty() || all.get(0).next > SystemClock.elapsedRealtime()) {
                    if (all != null && all.isEmpty()) mWaiting.remove(app);
                    mWorks.remove(app);  // (look() goes on when it is time)
                    return;
                }
                one = all.get(0);
            }
            String why = System.currentTimeMillis() > one.until ? "it is too old" : Installed.get(app) == null ? "the app is not installed" : null;
            boolean done = why != null;
            if (!done && asleep(app) && !Shell.running(app)) {
                one.next = SystemClock.elapsedRealtime() + HELD;  // until the person opens it
                continue;
            }
            if (!done) {
                try {
                    Door.tellNow(app, one.intent, one.type);
                    Main.step(app + " has its message");
                    done = true;
                } catch (Exception e) {
                    one.next = SystemClock.elapsedRealtime() + (15_000L << one.tries);
                    if (++one.tries >= TRIES) why = "the app did not take it " + TRIES + " times";
                    done = why != null;
                    System.err.println("engine: " + app + " did not take a message: " + e);
                }
            }
            if (why != null) System.err.println("engine: a message for " + app + " is deleted: " + why);
            if (!done) continue;
            synchronized (this) {
                List<One> all = mWaiting.get(app);
                if (all != null) all.remove(one);
                delete(one);
            }
        }
    }

    /** The person said that it does nothing while it is closed. */
    private static boolean asleep(String app) {
        String all = Settings.Global.getString(ActivityThread.currentApplication().getContentResolver(), "engine_asleep_apps");
        return all != null && List.of(all.split(" ")).contains(app);
    }

    // ---------------------------------------------------------------- how long the connection stays
    /** Whether Google's services go on without a window: an app waits for messages, or one is on its way. */
    static boolean stay() {
        if (!here()) return false;
        synchronized (sThis) {
            if (!sThis.mWorks.isEmpty()) return true;
            long now = SystemClock.elapsedRealtime();
            if (sThis.mLooked == 0 || now - sThis.mLooked > 30_000) {
                sThis.mWanted = wanted();
                sThis.mLooked = now;
            }
            return sThis.mWanted;
        }
    }

    /** Those that asked for messages are in a list of microG.  Of what use is a connection for those that are gone or asleep? */
    private static boolean wanted() {
        File file = ActivityThread.currentApplication().getDatabasePath("gcmstatus");
        if (asleep(Guests.SERVICES) || !file.exists()) return false;
        try (SQLiteDatabase list = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING);
                Cursor all = list.rawQuery("SELECT DISTINCT package_name FROM registrations", null)) {
            while (all.moveToNext()) {
                String app = all.getString(0);
                if (Installed.get(app) != null && !asleep(app)) return true;
            }
        } catch (RuntimeException e) {
            System.err.println("engine: who waits for messages is not known: " + e);
        }
        return false;
    }

    /** Once a minute: what is still to be given, and whether anybody waits. */
    private void look() {
        while (true) {
            SystemClock.sleep(mWaiting.isEmpty() ? 60_000 : 5000);
            synchronized (this) {
                for (Map.Entry<String, List<One>> e : mWaiting.entrySet()) {
                    if (!e.getValue().isEmpty() && e.getValue().get(0).next <= SystemClock.elapsedRealtime()) work((String) e.getKey());
                }
            }
            boolean now = stay();
            if (now == mSaid) continue;
            mSaid = now;
            Main.step(now ? "apps wait for messages" : "no app waits for messages");
            Alarms.changed();  // (so that Windows opens it again with the computer, or not)
            if (!now) Activities.idle();
        }
    }

    private Messages() {}
}
