// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.AlarmManager;
import android.app.IAlarmListener;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.os.WorkSource;
import android.util.Base64;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * IAlarmManager.  On a phone the lists of alarms and of jobs are the system's, and live on when the
 * process of the app ends.  Here they are in files of the app, and it takes them up again at its next
 * start.  When that has to be is in one more file: runtime/wake.cc has Windows open the app then.
 *
 * An app that waits for something in the background, and says so in a notification, wants to go on after the computer was
 * off.  That is there too ("boots").
 *
 * What only this process understands (a listener, an intent with an object in it) ends with it, as on a phone.
 */
@Kin.Shared
final class Alarms {
    private static final String ALARMS = "alarms.txt", JOBS = "jobs.txt", DUE = "due.txt";
    private static final long SOON = 20_000;  // (wake.cc opens the app some seconds before)
    private static final long EXACT_ENOUGH = 3600_000;  // an app that names a longer time than this does not wait for a minute
    // What a phone takes from an app (MIN_FUTURITY and MIN_INTERVAL of AlarmManagerService).  Many ask for less, and do not know it.
    private static final long NEAREST = 5000, OFTENEST = 60_000;

    private final class Alarm implements Runnable {
        IBinder key;
        PendingIntent intent;
        IAlarmListener listener;
        long at;       // in uptimeMillis()
        long window;   // 0: at this time and no other, below 0: the system may choose
        long every;    // 0: once
        AlarmManager.AlarmClockInfo clock;

        @Override public void run() {
            synchronized (Alarms.this) {
                if (mAlarms.get(key) != this) return;
                Activities.given();  // (before soon() no longer has it)
                if (every > 0) {
                    long now = SystemClock.uptimeMillis();
                    at += (Math.max(0, now - at) / every + 1) * every;  // (missed ones come once)
                    Main.handler().postDelayed(this, at - now);
                } else {
                    mAlarms.remove(key);
                }
            }
            changed();
            try {
                if (intent != null) intent.send();
                else listener.doAlarm(Services.make(android.app.IAlarmCompleteListener.class, new Object()));
            } catch (Exception e) {  // CanceledException, RemoteException (the classes to compile with do not say what a method throws)
                System.err.println("engine: an alarm does not come: " + e);
            }
        }

        boolean exact() {
            return clock != null || window >= 0 && window <= EXACT_ENOUGH && every == 0;
        }
    }

    private static Alarms sThis;
    private static boolean sWrites;
    private static long sUsed;
    private final Map<IBinder, Alarm> mAlarms = new HashMap<>();
    private boolean mBegan;

    Alarms() {
        sThis = this;
        if (Kin.sName != null) return;
        sUsed = number(lines(DUE), "used");
        List<String> alarms = lines(ALARMS), jobs = lines(JOBS);
        // (Android may write its objects in another way in its next version.  A phone forgets the lists too when it gets one.)
        if (!alarms.isEmpty() && alarms.get(0).equals(Build.FINGERPRINT)) {
            for (String line : alarms.subList(1, alarms.size())) restore(line.split(" "));
        }
        if (!jobs.isEmpty() && jobs.get(0).equals(Build.FINGERPRINT)) {
            for (String line : jobs.subList(1, jobs.size())) Jobs.sThis.restore(line);
        }
    }

    private void restore(String[] parts) {
        Alarm alarm = new Alarm();
        alarm.at = SystemClock.uptimeMillis() + Math.max(0, Long.parseLong(parts[0]) - System.currentTimeMillis());
        alarm.window = Long.parseLong(parts[1]);
        alarm.every = every(Long.parseLong(parts[2]));
        if (parts[3].equals("1")) alarm.clock = new AlarmManager.AlarmClockInfo(Long.parseLong(parts[0]), null);
        alarm.intent = Broadcasts.sThis.restore(Base64.decode(parts[4], 0));
        alarm.key = alarm.intent.getTarget().asBinder();
        mAlarms.put(alarm.key, alarm);
    }

    /** The app is there, and hears what was due while it was closed. */
    static void begin() {
        synchronized (sThis) {
            sThis.mBegan = true;
            long now = SystemClock.uptimeMillis();
            for (Alarm alarm : sThis.mAlarms.values()) Main.handler().postDelayed(alarm, Math.max(0, alarm.at - now));
        }
        Jobs.sThis.begin();
    }

    // ---------------------------------------------------------------- the files
    /** What a time of uptimeMillis() is on the clock. */
    static long clock(long uptime) {
        return System.currentTimeMillis() + uptime - SystemClock.uptimeMillis();
    }

    private static List<String> lines(String name) {
        File file = Shell.own(name);
        if (!file.exists()) return new ArrayList<>();
        try {
            return Files.readAllLines(file.toPath());
        } catch (IOException e) {
            System.err.println("engine: what the app does later cannot be read: " + e);
            return new ArrayList<>();
        }
    }

    private static long number(List<String> lines, String name) {
        for (String line : lines) if (line.startsWith(name + " ")) return Long.parseLong(line.substring(name.length() + 1));
        return 0;
    }

    /** The person sees the app now: one that is used works more often while it is closed. */
    static void used() {
        sUsed = System.currentTimeMillis();
        changed();
    }

    /** One of the lists is another one now.  (Many change several at once.) */
    static void changed() {
        synchronized (Alarms.class) {
            if (sWrites || sThis == null || Kin.sName != null) return;
            sWrites = true;
        }
        Main.handler().postDelayed(Alarms::write, 200);
    }

    /** Writes what changed; also when the app ends. */
    static void write() {
        synchronized (Alarms.class) {
            if (!sWrites) return;
            sWrites = false;
        }
        List<String> alarms = new ArrayList<>(List.of(Build.FINGERPRINT)), jobs = new ArrayList<>(alarms);
        long exact = 0, rings = 0, later = Jobs.sThis.next();
        synchronized (sThis) {
            for (Alarm alarm : sThis.mAlarms.values()) {
                byte[] kept = alarm.intent == null ? null : Broadcasts.sThis.keep(alarm.intent);
                if (kept == null) continue;
                long at = clock(alarm.at);
                alarms.add(at + " " + alarm.window + " " + alarm.every + " " + (alarm.clock != null ? 1 : 0) + " "
                        + Base64.encodeToString(kept, Base64.NO_WRAP));
                if (!alarm.exact()) {
                    later = later == 0 ? at : Math.min(later, at);
                } else if (exact == 0 || at < exact) {
                    exact = at;
                    rings = alarm.clock != null ? at : 0;
                }
            }
        }
        jobs.addAll(Jobs.sThis.keep());
        try {
            write(ALARMS, alarms);
            write(JOBS, jobs);
            write(DUE, List.of("exact " + exact, "rings " + rings, "later " + later, "used " + sUsed,
                    "boots " + (Workers.sThis.boots() || Messages.stay() ? 1 : 0)));
        } catch (IOException e) {
            System.err.println("engine: what the app does later is not kept: " + e);
            return;
        }
        Main.step("later: " + (alarms.size() - 1) + " alarms, " + (jobs.size() - 1) + " jobs");
        if (Desktop.there()) Shell.due();
    }

    private static void write(String name, List<String> lines) throws IOException {
        Durable.write(Shell.own(name), lines);
    }

    /** What the system itself says to the app again and again, also when it is closed.  every: 0: no more. */
    static void repeat(PendingIntent intent, long every) {
        if (every == 0) sThis.remove(intent, null);
        else sThis.set(null, AlarmManager.RTC, System.currentTimeMillis() + every, -1, every, 0, intent, null, null, null, null);
    }

    /** Is there one within seconds? */
    static boolean soon() {
        synchronized (sThis) {
            for (Alarm alarm : sThis.mAlarms.values()) if (alarm.exact() && alarm.at - SystemClock.uptimeMillis() < SOON) return true;
        }
        return false;
    }

    /** The app deletes all that it has. */
    static void drop() {
        sThis.removeAll(null);
        Jobs.sThis.cancelAll();
    }

    /** The person stopped an app that has ended by now, or deleted its data: nothing of it goes on, as on a phone. */
    static void forget(String app) {
        File folder = new File("/data/system/boxes", app);
        for (String name : new String[] {ALARMS, JOBS, DUE}) {
            File file = new File(folder, name);
            if (file.exists() && !file.delete()) System.err.println("engine: " + file + " stays");
        }
        Shell.due();
    }

    // ---------------------------------------------------------------- what apps ask
    synchronized void set(String name, int kind, long when, long window, long every, int flags,
            PendingIntent intent, IAlarmListener listener, String tag, WorkSource source,
            AlarmManager.AlarmClockInfo clock) {
        boolean wall = kind == AlarmManager.RTC || kind == AlarmManager.RTC_WAKEUP;
        long wait = Math.max(NEAREST, when - (wall ? System.currentTimeMillis() : SystemClock.elapsedRealtime()));
        Alarm alarm = new Alarm();
        alarm.key = intent != null ? intent.getTarget().asBinder() : listener.asBinder();
        alarm.intent = intent;
        alarm.listener = listener;
        alarm.at = SystemClock.uptimeMillis() + wait;
        alarm.window = window;
        alarm.every = every(every);
        alarm.clock = clock;
        Alarm before = mAlarms.put(alarm.key, alarm);
        if (before != null) Main.handler().removeCallbacks(before);
        if (mBegan) Main.handler().postDelayed(alarm, wait);
        if (intent != null || before != null) changed();
    }

    private static long every(long asked) {
        return asked > 0 ? Math.max(OFTENEST, asked) : 0;
    }

    synchronized void remove(PendingIntent intent, IAlarmListener listener) {
        Alarm alarm = mAlarms.remove(intent != null ? intent.getTarget().asBinder() : listener.asBinder());
        if (alarm == null) return;
        Main.handler().removeCallbacks(alarm);
        changed();
    }

    synchronized void removeAll(String name) {
        for (Alarm alarm : mAlarms.values()) Main.handler().removeCallbacks(alarm);
        mAlarms.clear();
        changed();
    }

    synchronized AlarmManager.AlarmClockInfo getNextAlarmClock(int user) {
        Alarm first = null;
        for (Alarm alarm : mAlarms.values()) if (alarm.clock != null && (first == null || alarm.at < first.at)) first = alarm;
        return first == null ? null : first.clock;
    }

    static final String CLOCK = "engine.clock";

    /** An app sets an alarm in our clock (android.provider.AlarmClock) and wants no screen for it: false where there is one to see. */
    static boolean asked(Intent intent, android.content.pm.ActivityInfo screen) {
        String own = Packages.sThis.mPackage.packageName;
        if (own.equals(CLOCK) || screen.permission == null) return false;
        if (Permissions.check(own, screen.permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Permission Denial: starting " + intent + " from " + own + " requires " + screen.permission);
        }
        boolean whole = android.provider.AlarmClock.ACTION_SET_ALARM.equals(intent.getAction()) ? intent.hasExtra(android.provider.AlarmClock.EXTRA_HOUR)
                : !android.provider.AlarmClock.ACTION_SET_TIMER.equals(intent.getAction()) || intent.hasExtra(android.provider.AlarmClock.EXTRA_LENGTH);
        if (!whole || !intent.getBooleanExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, false)) return false;
        Door.tell(CLOCK, new Intent(intent).setComponent(new android.content.ComponentName(CLOCK, "engine.home.Asked")), null);
        return true;
    }

    boolean canScheduleExactAlarms(String name) {
        return true;
    }

    boolean hasScheduleExactAlarm(String name, int user) {
        return true;
    }
}
