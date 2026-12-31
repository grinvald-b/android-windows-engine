// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.accounts.Account;
import android.accounts.AccountAuthenticatorResponse;
import android.accounts.AccountManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;

import java.util.concurrent.CountDownLatch;

/** The parts of an app that are not screens. */
public final class Parts {
    static final CountDownLatch HEARD = new CountDownLatch(1), STARTED = new CountDownLatch(1);

    /** Runs until it is stopped. */
    public static final class Steady extends Service {
        @Override public IBinder onBind(Intent intent) {
            return null;
        }
    }

    public static final class Helper extends Service {
        final class Link extends Binder {
            int twice(int n) {
                return 2 * n;
            }
        }

        @Override public int onStartCommand(Intent intent, int flags, int id) {
            STARTED.countDown();
            stopSelf();
            return START_NOT_STICKY;
        }

        @Override public IBinder onBind(Intent intent) {
            return new Link();
        }
    }

    public static final class Listener extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if ("hear".equals(intent.getAction())) HEARD.countDown();
            if ("again".equals(intent.getAction())) again(context);
            if ("ring".equals(intent.getAction())) rang(context, intent.getStringExtra("file"), intent.getBooleanExtra("screen", false));
        }
    }

    /** One of those that hear something in turns (turns()): it answers later, from another thread. */
    public static final class Turn extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            boolean turns = isOrderedBroadcast();
            PendingResult result = goAsync();
            new Thread(() -> {
                android.os.SystemClock.sleep(200);
                if (turns) result.setResult(result.getResultCode() + 1, result.getResultData() + "M", result.getResultExtras(true));
                if (turns && intent.hasExtra("stop")) result.abortBroadcast();
                result.finish();
            }, "turn").start();
        }
    }

    /** sendOrderedBroadcast: those that hear it do so by their priority, each sees the answer of the one before, and one may keep it. */
    static String turns(Context context) throws Exception {
        java.util.concurrent.BlockingQueue<String> ends = new java.util.concurrent.LinkedBlockingQueue<>();
        class One extends BroadcastReceiver {
            private final String mName;

            One(String name) {
                mName = name;
            }

            @Override public void onReceive(Context c, Intent intent) {
                if (isOrderedBroadcast()) setResult(getResultCode() + 1, getResultData() + mName, getResultExtras(true));
                else ends.add(mName + " hears it out of turn");
            }
        }
        BroadcastReceiver low = new One("Z"), high = new One("A"), last = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                ends.add(getResultCode() + " " + getResultData());
            }
        };
        android.content.IntentFilter first = new android.content.IntentFilter("org.example.checks.TURN"), after = new android.content.IntentFilter("org.example.checks.TURN");
        first.setPriority(5);
        after.setPriority(1);
        context.registerReceiver(low, after, Context.RECEIVER_NOT_EXPORTED);
        context.registerReceiver(high, first, Context.RECEIVER_NOT_EXPORTED);
        try {
            Intent intent = new Intent("org.example.checks.TURN").setPackage(context.getPackageName());
            context.sendOrderedBroadcast(intent, null, last, null, 10, "", null);
            context.sendOrderedBroadcast(new Intent(intent).putExtra("stop", true), null, last, null, 0, "", null);  // (it waits for the first)
            PendingIntent.getBroadcast(context, 9, intent, PendingIntent.FLAG_IMMUTABLE).send(context, 20, null,
                    (sent, i, code, data, extras) -> ends.add(code + " " + data), null);
            String all = ends.poll(15, java.util.concurrent.TimeUnit.SECONDS) + ", " + ends.poll(15, java.util.concurrent.TimeUnit.SECONDS) + ", " + ends.poll(15, java.util.concurrent.TimeUnit.SECONDS);
            if (!all.equals("13 AMZ, 2 AM, 23 nullAMZ")) throw new IllegalStateException("heard: " + all);
            return all;
        } finally {
            context.unregisterReceiver(low);
            context.unregisterReceiver(high);
        }
    }

    /** It calls itself again at once, for ever (tests/background.ps1). */
    static void again(Context context) {
        PendingIntent next = PendingIntent.getBroadcast(context, 6, new Intent(context, Listener.class).setAction("again"), PendingIntent.FLAG_IMMUTABLE);
        context.getSystemService(android.app.AlarmManager.class).setExact(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis(), next);
    }

    /** What the app does at a time when it may be closed (tests/wake.ps1). */
    static void rang(Context context, String file, boolean screen) {
        note(context, file);
        NotificationManager all = context.getSystemService(NotificationManager.class);
        all.createNotificationChannel(new NotificationChannel("later", "Later", NotificationManager.IMPORTANCE_HIGH));
        Notification.Builder one = new Notification.Builder(context, "later").setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(file).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, 1, new Intent(context, ChecksActivity.class).putExtra("only", "seen"), PendingIntent.FLAG_IMMUTABLE));
        if (screen) {
            one.setCategory(Notification.CATEGORY_ALARM).setFullScreenIntent(PendingIntent.getActivity(context, 2,
                    new Intent(context, ChecksActivity.class).putExtra("only", "rings"), PendingIntent.FLAG_IMMUTABLE), true);
        }
        all.notify(7, one.build());
    }

    static void note(Context context, String file) {
        try {
            java.nio.file.Files.writeString(new java.io.File(context.getFilesDir(), file).toPath(), String.valueOf(System.currentTimeMillis()));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    public static final class Later extends JobService {
         public boolean onStartJob(JobParameters what) {
            note(this, "job.txt");
            return false;
        }

         public boolean onStopJob(JobParameters what) {
            return false;
        }
    }

    /** Runs when something on the shelf changes, and then waits for the next change, as galleries do. */
    public static final class Watcher extends JobService {
        static final Uri SHELF = Uri.parse("content://org.example.checks.shelf/watched");
        static final java.util.concurrent.LinkedBlockingQueue<String> sRuns = new java.util.concurrent.LinkedBlockingQueue<>();

        static void watch(Context context, long latest) {
            android.app.job.JobInfo.Builder job = new android.app.job.JobInfo.Builder(6, new android.content.ComponentName(context, Watcher.class))
                    .addTriggerContentUri(new android.app.job.JobInfo.TriggerContentUri(SHELF,
                            android.app.job.JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                    .setTriggerContentUpdateDelay(500).setTriggerContentMaxDelay(3000);
            if (latest > 0) job.setOverrideDeadline(latest);
            context.getSystemService(android.app.job.JobScheduler.class).schedule(job.build());
        }

        @Override public boolean onStartJob(JobParameters what) {
            java.util.TreeSet<String> changed = new java.util.TreeSet<>();
            if (what.getTriggeredContentUris() != null) for (Uri one : what.getTriggeredContentUris()) changed.add(one.getLastPathSegment());
            sRuns.add(java.util.Arrays.toString(what.getTriggeredContentAuthorities()) + " " + changed + (what.isOverrideDeadlineExpired() ? " late" : ""));
            if (!what.isOverrideDeadlineExpired()) watch(this, 0);
            return false;
        }

        @Override public boolean onStopJob(JobParameters what) {
            return false;
        }
    }

    public static final class Shelf extends ContentProvider {
        @Override public boolean onCreate() {
            return true;
        }

        @Override public Cursor query(Uri uri, String[] columns, String where, String[] values, String order) {
            MatrixCursor c = new MatrixCursor(new String[] {"name"});
            c.addRow(new Object[] {uri.getLastPathSegment()});
            return c;
        }

        @Override public String getType(Uri uri) {
            return "text/plain";
        }

        /** What Much shares. */
        @Override public android.os.ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
            if ("photo".equals(uri.getLastPathSegment())) {  // (Photos: a place for the camera app)
                return android.os.ParcelFileDescriptor.open(new java.io.File(getContext().getCacheDir(), "photo.jpg"),
                        android.os.ParcelFileDescriptor.parseMode(mode) | android.os.ParcelFileDescriptor.MODE_CREATE);
            }
            java.io.File file = new java.io.File(getContext().getCacheDir(), "shelf.txt");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                out.write(("תוכן של " + uri.getLastPathSegment()).getBytes("UTF-8"));
            } catch (java.io.IOException e) {
                throw new java.io.FileNotFoundException(e.toString());
            }
            return android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY);
        }

        @Override public Uri insert(Uri uri, ContentValues values) {
            return Uri.withAppendedPath(uri, values.getAsString("name"));
        }

        @Override public int delete(Uri uri, String where, String[] values) {
            return 1;
        }

        @Override public int update(Uri uri, ContentValues v, String where, String[] values) {
            return 1;
        }
    }

    /** As an app that plays music: it goes on for a while. */
    public static final class Player extends Service {
        private static String ids(NotificationManager manager) {
            java.util.Set<Integer> ids = new java.util.TreeSet<>();
            for (android.service.notification.StatusBarNotification notice : manager.getActiveNotifications())
                ids.add(notice.getId());
            return ids.toString();
        }

        @Override public int onStartCommand(Intent intent, int flags, int id) {
            if (intent != null && intent.getBooleanExtra("detachNotice", false)) {
                NotificationManager manager = getSystemService(NotificationManager.class);
                manager.cancel(9);
                System.out.println("PLAYER protected " + ids(manager));
                manager.cancelAll();
                System.out.println("PLAYER protectedAll " + ids(manager));
                stopForeground(STOP_FOREGROUND_DETACH);
                startForeground(11, musicNotice(this));
                stopForeground(STOP_FOREGROUND_REMOVE);
                System.out.println("PLAYER detached " + ids(manager));
                manager.cancel(9);
                System.out.println("PLAYER cleared " + ids(manager));
                stopSelf();
                return START_NOT_STICKY;
            }
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("music", "Music", NotificationManager.IMPORTANCE_LOW));
            startForeground(7, new Notification.Builder(this, "music").setSmallIcon(android.R.drawable.ic_media_play)
                    .setAutoCancel(true).setContentTitle("שיר").setContentText("זמר").build());
            if (intent != null && intent.getBooleanExtra("rotateNotice", false)) {
                NotificationManager manager = getSystemService(NotificationManager.class);
                System.out.println("PLAYER initial " + ids(manager));
                startForeground(8, new Notification.Builder(this, "music").setSmallIcon(android.R.drawable.ic_media_play)
                        .setContentTitle("Next").build());
                System.out.println("PLAYER replaced " + ids(manager));
                stopForeground(STOP_FOREGROUND_REMOVE);
                System.out.println("PLAYER removed " + ids(manager));
                startForeground(9, musicNotice(this));
                startForegroundService(new Intent(this, SecondPlayer.class));
                return START_NOT_STICKY;
            }
            new Handler().postDelayed(this::stopSelf, 30_000);
            return START_NOT_STICKY;
        }

        @Override public IBinder onBind(Intent intent) {
            return null;
        }
    }

    private static Notification musicNotice(Service owner) {
        return new Notification.Builder(owner, "music").setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Shared").build();
    }

    public static final class SecondPlayer extends Service {
        @Override public int onStartCommand(Intent intent, int flags, int id) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            startForeground(9, musicNotice(this));
            startForeground(10, musicNotice(this));
            System.out.println("PLAYER shared " + Player.ids(manager));
            stopForeground(STOP_FOREGROUND_REMOVE);
            System.out.println("PLAYER retained " + Player.ids(manager));
            startService(new Intent(this, Player.class).putExtra("detachNotice", true));
            stopSelf();
            return START_NOT_STICKY;
        }

        @Override public IBinder onBind(Intent intent) { return null; }
    }

    /** Makes accounts. */
    public static final class Keeper extends Service {
        @Override public IBinder onBind(Intent intent) {
            return new Maker(this).getIBinder();
        }
    }

    private static final class Maker extends android.accounts.AbstractAccountAuthenticator {
        private final Context mContext;

        Maker(Context context) {
            super(context);
            mContext = context;
        }

        private static Bundle facts(Account account) {
            Bundle facts = new Bundle();
            facts.putString(AccountManager.KEY_ACCOUNT_NAME, account.name);
            facts.putString(AccountManager.KEY_ACCOUNT_TYPE, account.type);
            return facts;
        }

        @Override public Bundle addAccount(AccountAuthenticatorResponse answer, String type, String token, String[] features,
                Bundle options) {
            Account account = new Account("new", type);
            AccountManager.get(mContext).addAccountExplicitly(account, null, null);
            answer.onResult(facts(account));  // (a null below means: the answer comes this way)
            return null;
        }

        @Override public Bundle getAuthToken(AccountAuthenticatorResponse answer, Account account, String kind, Bundle options) {
            Bundle result = facts(account);
            result.putString(AccountManager.KEY_AUTHTOKEN, kind + " of " + account.name);
            return result;
        }

        @Override public Bundle hasFeatures(AccountAuthenticatorResponse answer, Account account, String[] features) {
            Bundle result = new Bundle();
            result.putBoolean(AccountManager.KEY_BOOLEAN_RESULT, features[0].equals("good"));
            return result;
        }

        @Override public Bundle editProperties(AccountAuthenticatorResponse answer, String type) {
            throw new UnsupportedOperationException();
        }

        @Override public Bundle confirmCredentials(AccountAuthenticatorResponse answer, Account account, Bundle options) {
            return null;
        }

        @Override public String getAuthTokenLabel(String kind) {
            return kind;
        }

        @Override public Bundle updateCredentials(AccountAuthenticatorResponse answer, Account account, String kind, Bundle options) {
            return null;
        }
    }

    private Parts() {}
}
