// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.content.pm.PackageManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.ToneGenerator;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES10;
import android.opengl.GLES20;
import android.os.Bundle;
import android.os.Environment;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Tries what apps use of a phone, one after the other, and says what works. */
public final class ChecksActivity extends Activity {
    private interface Check {
        /** Returns a few words about what it saw, or fails. */
        String run() throws Exception;
    }

    private LinearLayout mList;
    private ViewGroup mStage;
    private int mPassed, mFailed;

    private boolean mSavesLate;
    private String mStops = "";

    /** Something that only needs time. */
    private static void work(long milliseconds) {
        double x = 1;
        for (long end = SystemClock.uptimeMillis() + milliseconds; SystemClock.uptimeMillis() < end; ) for (int i = 0; i < 10_000; i++) x = Math.sin(x) + 1;
        if (x == 0) throw new AssertionError();
    }

    /** As many apps do: another thread writes when the screen is left, and takes its time. */
    @Override protected void onStop() {
        super.onStop();
        // (app.yml closes the window, and reference.sh goes to the home screen: the task is there, and nobody sees it)
        for (android.app.ActivityManager.AppTask task : getSystemService(android.app.ActivityManager.class).getAppTasks()) {
            java.util.regex.Matcher seen = java.util.regex.Pattern.compile("isVisible=(\\w+)").matcher(task.getTaskInfo().toString());
            System.out.println("stopped: running " + task.getTaskInfo().isRunning + ", visible " + (seen.find() ? seen.group(1) : "?")
                    + ", screens " + task.getTaskInfo().numActivities);
        }
        System.out.flush();
        if (!mSavesLate) return;
        if (mStops.equals("stops slowly")) SystemClock.sleep(3000);  // (as one that waits for a lock; only then it begins to save)
        if (mStops.equals("hangs")) SystemClock.sleep(100_000);
        if (mStops.equals("works long")) {  // (as one that waits until another thread has drawn)
            Thread works = new Thread(() -> work(14_000));
            works.start();
            try { works.join(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
        }
        final java.io.File file = new java.io.File(getFilesDir(), "late.txt");
        new Thread(() -> {
            SystemClock.sleep(1200);
            try (java.io.FileWriter out = new java.io.FileWriter(file, true)) {
                out.write("saved\n");
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }).start();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        mStage = new LinearLayout(this);
        all.addView(mStage, new LinearLayout.LayoutParams(-1, 120));
        ScrollView scroll = new ScrollView(this);
        mList = new LinearLayout(this);
        mList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(mList);
        all.addView(scroll);
        setContentView(all);
        if (Intent.ACTION_SEND.equals(getIntent().getAction()) && !getIntent().hasExtra("only")) {  // (tests/hands.ps1)
            Dragging.shared(this, getIntent());
            return;
        }
        String only = getIntent().getStringExtra("only");
        if ("rotateNotice".equals(only))
            startForegroundService(new Intent(this, Parts.Player.class).putExtra("rotateNotice", true));
        if ("background".equals(only)) startForegroundService(new Intent(this, Parts.Player.class));  // (tests/background.ps1)
        if ("crash".equals(only)) {  // (tests/phone.ps1)
            mList.postDelayed(() -> { throw new IllegalStateException("as asked"); }, 1500);
            return;
        }
        if (only != null && only.startsWith("a bank")) {  // (tests/phone.ps1 is the person, for whom the screen has to go on)
            new Thread(() -> {
                try {
                    say("PASS " + only + ": " + Bank.check(this, only), Color.BLACK);
                } catch (Throwable e) {
                    e.printStackTrace();
                    say("FAIL " + only + ": " + e, Color.RED);
                }
            }).start();
            return;
        }
        if (only != null && java.util.List.of("saves late", "stops slowly", "works long", "hangs", "is busy").contains(only)) {  // (tests/background.ps1 closes the window)
            mSavesLate = true;
            mStops = only;
            if (only.equals("is busy")) {
                new android.os.Handler(getMainLooper()).postDelayed(() -> {
                    try { new java.io.File(getFilesDir(), "busy.txt").createNewFile(); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
                    work(9000);
                }, 2000);
            }
            say("PASS saves late: when it is closed", Color.BLACK);
            return;
        }
        if ("again".equals(only)) {  // (tests/background.ps1)
            Parts.again(this);
            say("PASS again: and again", Color.BLACK);
            return;
        }
        if ("finishes".equals(only)) {  // (tests/background.ps1)
            Runtime.getRuntime().addShutdownHook(new Thread(() -> SystemClock.sleep(3600_000)));  // (no phone runs it when it ends an app)
            say("PASS finishes: by itself", Color.BLACK);
            mList.postDelayed(this::finish, 1500);
            return;
        }
        if ("seen".equals(only) || "rings".equals(only)) {  // (tests/wake.ps1)
            Parts.note(this, only + ".txt");
            say("PASS " + only, Color.BLACK);
            return;
        }
        if ("later".equals(only)) {  // (tests/wake.ps1 closes the app, and it has to do this all the same)
            later(getIntent().getStringExtra("what"), Long.parseLong(getIntent().getStringExtra("seconds")));
            return;
        }
        if ("picture".equals(only) || "live".equals(only)) {  // (tests/phone.ps1: a wallpaper)
            Moving.give(this, "live".equals(only));
            return;
        }
        if ("exploreFocus".equals(only)) {
            exploreFocus();
            return;
        }
        if ("field".equals(only)) {  // (tests/phone.ps1: a keyboard on the screen)
            Typing.field(this);
            return;
        }
        if ("sign".equals(only)) {  // (tests/passwords.ps1)
            Vault.sign(this);
            return;
        }
        if ("gives much".equals(only)) {  // (tests/much.ps1)
            mList.postDelayed(() -> Much.give(this), 1000);
            return;
        }
        if ("a link".equals(only)) {  // (tests/much.ps1)
            mList.postDelayed(() -> Much.link(this), 1000);
            return;
        }
        if ("much".equals(only)) {
            Much.got(this);
            return;
        }
        if ("offer".equals(only)) {  // (tests/phone.ps1: a widget)
            mList.post(() -> Widget.offer(this));
            return;
        }
        if ("notices".equals(only)) {  // (tests/phone.ps1: the person finds them on the home screen)
            notices();
            return;
        }
        if ("settings".equals(only)) {  // (tests/phone.ps1 is the person there)
            mSettings = 1;
            mList.postDelayed(() -> startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.fromParts("package", getPackageName(), null)), 79), 1500);
            return;
        }
        if ("ask".equals(only)) {  // (tests/google.txt: another hand touches the answer)
            mAsked = SystemClock.uptimeMillis();
            requestPermissions(new String[] {"android.permission.READ_CALENDAR", "android.permission.POST_NOTIFICATIONS"}, 7);
            mList.postDelayed(() -> { if (mAsked != 0) say("FAIL ask: no answer came", Color.RED); }, 14_000);
            return;
        }
        if ("admin".equals(only)) {  // (tests/box.ps1 is the person, who says yes)
            mAdmin = Admin.before(this);
            Admin.ask(this, mAdminAsked);
            return;
        }
        if ("low".equals(only)) {  // (tests/low.ps1 takes the memory of the computer)
            say("waits until there is hardly any memory", Color.BLACK);
            return;
        }
        if ("people".equals(only)) {  // (tests/home.txt: Android's own contacts and calendars)
            People.begin(this);
            return;
        }
        if ("plays".equals(only)) {  // (tests/hands.ps1 has a keyboard with keys for music)
            Playing.begin(this);
            return;
        }
        if ("loads".equals(only)) {  // (tests/home.txt)
            Loading.begin(this);
            return;
        }
        if ("rights".equals(only)) {
            People.rights(this);
            return;
        }
        if ("reminds".equals(only)) {
            People.reminds(this);
            return;
        }
        if ("alarms".equals(only)) {  // (tests/alarm.ps1 hears them)
            Alarming.ask(this);
            return;
        }
        if ("photos".equals(only)) {  // (tests/photos.ps1 takes them)
            mList.postDelayed(() -> Photos.ask(this, Photos.SMALL), 1500);
            return;
        }
        if ("person".equals(only)) {  // (tests/phone.ps1 chooses somebody)
            mList.postDelayed(() -> People.pick(this), 1500);
            return;
        }
        if ("hands".equals(only)) {  // (tests/hands.ps1 has a mouse and fingers)
            setContentView(new Hands(this));
            return;
        }
        if ("drags".equals(only)) {
            Dragging.show(this);
            return;
        }
        if ("enter".equals(only)) {  // (tests/home.txt: Enter in fields that wait for the key of a keyboard on the screen)
            Typing.enter(this);
            return;
        }
        if ("turned".equals(only)) {  // (tests/home.txt: buttons whose corner 0,0 is not the upper left one)
            android.widget.LinearLayout buttons = new android.widget.LinearLayout(this);
            buttons.setOrientation(android.widget.LinearLayout.VERTICAL);
            buttons.setPadding(120, 60, 0, 0);
            java.util.Set<String> pressed = new java.util.TreeSet<>();
            for (String name : new String[] {"half", "mirror", "small", "quarter"}) {
                android.widget.Button one = new android.widget.Button(this);
                one.setText("turned " + name);
                one.setOnClickListener(v -> {
                    pressed.add(name);
                    System.out.println("TURNED " + pressed);
                    System.out.flush();
                });
                if (name.equals("half")) one.setRotation(180);
                if (name.equals("mirror")) one.setScaleX(-1);
                if (name.equals("small")) { one.setScaleX(0.3f); one.setScaleY(0.3f); }
                if (name.equals("quarter")) one.setRotation(90);
                android.widget.LinearLayout.LayoutParams size = new android.widget.LinearLayout.LayoutParams(120, 48);
                size.topMargin = 60;
                buttons.addView(one, size);
            }
            setContentView(buttons);
            return;
        }
        String who = getIntent().getStringExtra("certificate");
        if (who != null) {  // (tests/certificates.ps1)
            android.security.KeyChain.choosePrivateKeyAlias(this, alias -> {
                System.out.println("CHOSEN " + (alias == null ? "none" : "one"));
                System.out.println("CERTIFICATE " + shown(who, alias));
                System.out.println("CERTIFICATE again " + shown(who, alias));
                // One that nobody gave to this app.
                System.out.println("OTHER " + given("f123456789abcdef") + " " + given("a name"));
                System.out.flush();
            }, getIntent().getStringArrayExtra("kinds"), null, "who.test", 443, null);
            return;
        }
        String pages = getIntent().getStringExtra("pages");
        if (pages != null) {  // (tests/internet.ps1)
            java.util.concurrent.LinkedBlockingQueue<String> changes = new java.util.concurrent.LinkedBlockingQueue<>();
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, Intent told) {
                    changes.add(String.valueOf(told.getParcelableExtra("android.intent.extra.PROXY_INFO", android.net.ProxyInfo.class)));
                }
            }, new android.content.IntentFilter(android.net.Proxy.PROXY_CHANGE_ACTION));
            new Thread(() -> {
                for (int times = getIntent().getIntExtra("times", 1); times > 0; times--) {
                    System.out.println("PROXY " + getSystemService(ConnectivityManager.class).getDefaultProxy());
                    for (String page : pages.split(",")) System.out.println("PAGE " + page + " " + read(page));
                    if (getIntent().getBooleanExtra("web", false)) for (String page : pages.split(",")) System.out.println("WEB " + page + " " + title(page));
                    if (times == 1) break;
                    System.out.println("PAGES wait");
                    System.out.flush();
                    try {
                        System.out.println("CHANGE " + changes.poll(60, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                System.out.println("PAGES end");
                System.out.flush();
            }, "pages").start();
            return;
        }
        new Thread(() -> {
            runAll(only);
            say("CHECKS " + mPassed + " passed, " + mFailed + " failed", mFailed == 0 ? 0xFF1B7F3B : Color.RED);
        }, "checks").start();
    }

    /** A chat with a face and buttons, two from a shop, and work that goes on.  What the person does with them is printed. */
    private void notices() {
        registerReceiver(new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, Intent told) {
                android.os.Bundle words = android.app.RemoteInput.getResultsFromIntent(told);
                System.out.println("NOTICE " + told.getStringExtra("what") + (words == null ? "" : ": " + words.getCharSequence("words")));
                System.out.flush();
            }
        }, new android.content.IntentFilter("org.example.checks.NOTICE"), RECEIVER_NOT_EXPORTED);
        getApplicationContext().registerComponentCallbacks(new android.content.ComponentCallbacks() {
            @Override public void onConfigurationChanged(android.content.res.Configuration now) {
                System.out.println("LOOK weight " + now.fontWeightAdjustment + " size " + now.fontScale);
                System.out.flush();
            }

            @Override public void onLowMemory() {}
        });
        getSystemService(android.view.accessibility.AccessibilityManager.class).addHighContrastTextStateChangeListener(getMainExecutor(), strong -> {
            System.out.println("LOOK strong words " + strong);
            System.out.flush();
        });
        NotificationManager n = getSystemService(NotificationManager.class);
        n.createNotificationChannel(new NotificationChannel("talk", "Talk", NotificationManager.IMPORTANCE_HIGH));
        n.createNotificationChannel(new NotificationChannel("work", "Work", NotificationManager.IMPORTANCE_LOW));
        n.notify(1, new Notification.Builder(this, "work").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("הורדה של תמונות")
                .setContentText("40 מתוך 100").setProgress(100, 40, false).setOngoing(true).build());
        for (int i = 2; i < 4; i++) {
            n.notify(i, new Notification.Builder(this, "talk").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("משלוח " + (i - 1))
                    .setContentText("החבילה בדרך").setGroup("shop").setDeleteIntent(told("gone " + i)).build());
        }
        android.graphics.Bitmap face = android.graphics.Bitmap.createBitmap(200, 200, android.graphics.Bitmap.Config.ARGB_8888);
        new android.graphics.Canvas(face).drawColor(0xFFE58A3C);
        n.notify(4, new Notification.Builder(this, "talk").setSmallIcon(android.R.drawable.ic_dialog_email).setContentTitle("סבתא").setLargeIcon(face)
                .setContentText("מתי אתם מגיעים?").setStyle(new Notification.BigTextStyle().bigText("מתי אתם מגיעים?\nהכנתי עוגה, והילדים כבר מחכים בחצר."))
                .addAction(new Notification.Action.Builder(null, "לענות", PendingIntent.getBroadcast(this, 77,
                        new Intent("org.example.checks.NOTICE").setPackage(getPackageName()).putExtra("what", "answered"), PendingIntent.FLAG_MUTABLE))
                        .addRemoteInput(new android.app.RemoteInput.Builder("words").build()).build())
                .addAction(new Notification.Action.Builder(null, "נקרא", told("read")).build())
                .setContentIntent(told("opened")).setAutoCancel(true).build());
        System.out.println("NOTICES " + n.getActiveNotifications().length);
        System.out.flush();
    }

    private PendingIntent told(String what) {
        return PendingIntent.getBroadcast(this, what.hashCode(), new Intent("org.example.checks.NOTICE").setPackage(getPackageName()).putExtra("what", what),
                PendingIntent.FLAG_IMMUTABLE);
    }

    /** What comes of a page: the names, the certificates and the way there must all work. */
    private boolean given(String alias) {
        try {
            return android.security.KeyChain.getPrivateKey(this, alias) != null || android.security.KeyChain.getCertificateChain(this, alias) != null;
        } catch (android.security.KeyChainException e) {
            return false;
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What a site says to whoever has this certificate. */
    private String shown(String page, String alias) {
        try {
            java.security.PrivateKey key = alias == null ? null : android.security.KeyChain.getPrivateKey(this, alias);
            java.security.cert.X509Certificate[] chain = alias == null ? null : android.security.KeyChain.getCertificateChain(this, alias);
            javax.net.ssl.X509ExtendedKeyManager own = new javax.net.ssl.X509ExtendedKeyManager() {
                @Override public String chooseClientAlias(String[] kinds, java.security.Principal[] by, java.net.Socket socket) { return alias; }
                @Override public java.security.cert.X509Certificate[] getCertificateChain(String name) { return chain; }
                @Override public java.security.PrivateKey getPrivateKey(String name) { return key; }
                @Override public String[] getClientAliases(String kind, java.security.Principal[] by) { return new String[] {alias}; }
                @Override public String[] getServerAliases(String kind, java.security.Principal[] by) { return null; }
                @Override public String chooseServerAlias(String kind, java.security.Principal[] by, java.net.Socket socket) { return null; }
            };
            javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
            context.init(alias == null ? null : new javax.net.ssl.KeyManager[] {own}, null, null);
            javax.net.ssl.HttpsURLConnection c = (javax.net.ssl.HttpsURLConnection) new java.net.URL(page).openConnection();
            c.setSSLSocketFactory(context.getSocketFactory());
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            try (java.io.InputStream in = c.getInputStream()) {
                return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8) + (key == null ? "" : ", the key " + (key.getEncoded() == null ? "stays" : "IS OPEN"));
            }
        } catch (Exception e) {
            return e.toString().replace('\n', ' ');
        }
    }

    /** What a WebView shows of it. */
    private String title(String page) {
        java.util.concurrent.LinkedBlockingQueue<String> said = new java.util.concurrent.LinkedBlockingQueue<>();
        runOnUiThread(() -> {
            android.webkit.WebView web = new android.webkit.WebView(this);
            web.setWebViewClient(new android.webkit.WebViewClient() {
                private String mWrong;

                @Override public void onReceivedError(android.webkit.WebView v, android.webkit.WebResourceRequest request, android.webkit.WebResourceError error) {
                    if (request.isForMainFrame()) mWrong = "error " + error.getErrorCode() + " " + error.getDescription();
                }

                @Override public void onPageFinished(android.webkit.WebView v, String url) {
                    said.add(mWrong != null ? mWrong : "title " + v.getTitle());
                    v.destroy();
                }
            });
            web.loadUrl(page);
        });
        try {
            return said.poll(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(String page) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(page).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            int size = 0;
            try (java.io.InputStream in = c.getInputStream()) {
                byte[] part = new byte[10000];
                for (int n; (n = in.read(part)) > 0;) size += n;
            }
            return c.getResponseCode() + " " + (size > 0);
        } catch (java.io.IOException e) {
            return e.toString().replace('\n', ' ');
        }
    }

    private long mAsked;
    private int mResumed;

    @Override protected void onResume() {
        super.onResume();
        mResumed++;
        // (Many apps go on only here, after the answer.)
        if (mAsked == -1) say(mResumed == 2 ? "PASS ask: goes on" : "FAIL ask: resumed " + mResumed, Color.BLACK);
        if (mAsked == -1) mAsked = 0;
        if (mSettings == 2) say("PASS settings: goes on after them", Color.BLACK);
        if (mSettings == 2) mSettings = 0;
    }

    private String mAdmin;  // what was wrong
    private int mAdminAsked;
    private int mSettings;  // 1: waits for the answer; 2: went there again, and wants none

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        long after = SystemClock.uptimeMillis() - mAsked;
        boolean right = after > 700 && request == 7 && results.length == 2;
        for (int i = 0; right && i < 2; i++) right = checkSelfPermission(names[i]) == results[i];
        say((right ? "PASS" : "FAIL") + " ask: " + Arrays.toString(results) + " after " + after + " ms", Color.BLACK);
        mAsked = -1;
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        say("LOW MEMORY", Color.BLACK);
        if (!"low".equals(getIntent().getStringExtra("only"))) return;
        try {
            java.nio.file.Files.write(new java.io.File(getFilesDir(), "low.txt").toPath(), new byte[] {1});
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void say(String words, int color) {
        System.out.println(words);
        System.out.flush();
        runOnUiThread(() -> {
            TextView t = new TextView(this);
            t.setText(words);
            t.setTextSize(11);
            t.setTextColor(color);
            mList.addView(t);
        });
    }

    /** The engine writes to the log where every thread waits. */
    private void tellThreads() {
        if (mTold) return;
        mTold = true;
        try (java.io.FileOutputStream shell = new java.io.FileOutputStream("/dev/engine/shell")) {
            shell.write("threads".getBytes());
        } catch (java.io.IOException e) {
            System.out.println("no threads: " + e);
        }
    }

    private boolean mTold;

    /** How much of the disk is whose. */
    private String room() throws Exception {
        android.app.usage.StorageStatsManager all = getSystemService(android.app.usage.StorageStatsManager.class);
        java.util.UUID disk = android.os.storage.StorageManager.UUID_DEFAULT;
        long whole = all.getTotalBytes(disk), left = all.getFreeBytes(disk);
        must(whole > left && left > 0, "there are " + left + " of " + whole);
        long before = all.queryStatsForUid(disk, android.os.Process.myUid()).getDataBytes();
        java.io.File file = new java.io.File(getFilesDir(), "room");
        java.nio.file.Files.write(file.toPath(), new byte[1 << 20]);
        android.app.usage.StorageStats now = all.queryStatsForPackage(disk, getPackageName(), android.os.Process.myUserHandle());
        file.delete();
        must(now.getDataBytes() >= before + (1 << 20) && now.getAppBytes() > 0, "it has " + now.getDataBytes() + " and had " + before + ", and is " + now.getAppBytes());
        try {
            all.queryStatsForPackage(disk, "com.android.settings", android.os.Process.myUserHandle());
        } catch (SecurityException e) {
            return "ok";
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "ok, there is no other";
        }
        throw new AssertionError("it knows how much another app has");
    }

    /** Dark or light only for this app, and also after it is opened again.  (No screen is opened for it: what is asked is a new context.) */
    private String ownNight() throws Exception {
        android.app.UiModeManager looks = getSystemService(android.app.UiModeManager.class);
        int all = looks.getNightMode();
        try {
            for (int mode : new int[] {android.app.UiModeManager.MODE_NIGHT_YES, android.app.UiModeManager.MODE_NIGHT_NO}) {
                looks.setApplicationNightMode(mode);
                int want = mode == android.app.UiModeManager.MODE_NIGHT_YES ? 0x20 : 0x10, is = 0;
                for (int i = 0; i < 50 && is != want; i++, Thread.sleep(100)) is = getApplicationContext().getResources().getConfiguration().uiMode & 0x30;
                must(is == want, "with " + mode + " the app is " + Integer.toHexString(is));
                must(looks.getNightMode() == all, "the others changed too");
            }
        } finally {
            looks.setApplicationNightMode(android.app.UiModeManager.MODE_NIGHT_AUTO);
        }
        return "ok";
    }

    private void check(String only, String name, Check check) {
        if (only != null && !Arrays.asList(only.split(",")).contains(name)) return;
        long start = SystemClock.uptimeMillis();
        AtomicReference<String> said = new AtomicReference<>();
        AtomicReference<Throwable> wrong = new AtomicReference<>();
        Thread main = getMainLooper().getThread();
        Thread t = new Thread(() -> {
            try {
                said.set(check.run());
            } catch (Throwable e) {
                Exception there = new Exception("(what the main thread did then)");
                there.setStackTrace(main.getStackTrace());
                e.addSuppressed(there);
                wrong.set(e);
            }
        }, name);
        t.start();
        try {
            t.join(name.equals("install") || name.equals("another process") ? 100_000 : 30_000);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (t.isAlive()) {
            Exception e = new Exception("still at it after 30 s");
            e.setStackTrace(t.getStackTrace());
            wrong.set(e);
            tellThreads();
        }
        long took = SystemClock.uptimeMillis() - start;
        if (wrong.get() == null) {
            mPassed++;
            say("PASS " + name + ": " + said.get() + " (" + took + " ms)", 0xFF1B7F3B);
        } else {
            mFailed++;
            say("FAIL " + name + ": " + wrong.get() + " (" + took + " ms)", Color.RED);
            wrong.get().printStackTrace(System.out);
        }
    }

    private static void must(boolean yes, String otherwise) {
        if (!yes) throw new AssertionError(otherwise);
    }

    private <T> T onScreen(java.util.concurrent.Callable<T> work) throws Exception {
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(work);
        runOnUiThread(task);
        return task.get(20, TimeUnit.SECONDS);
    }

    private void verifyRinger(AudioManager audio, int expected) throws Exception {
        int setting = android.provider.Settings.Global.getInt(getContentResolver(), "mode_ringer");
        int actual = audio.getRingerMode();
        must(setting == expected && actual == expected,
                "expected " + expected + ", settings " + setting + ", audio " + actual);
    }

    /** tests/ringer.txt uses a fresh disposable root and a new process for each step. */
    private String ringer(String step) throws Exception {
        AudioManager audio = getSystemService(AudioManager.class);
        int normal = AudioManager.RINGER_MODE_NORMAL;
        int silent = AudioManager.RINGER_MODE_SILENT;
        int vibrate = AudioManager.RINGER_MODE_VIBRATE;
        int before = step.equals("ringerVibrate") ? silent : step.equals("ringerRestore") ? vibrate : normal;
        int after = step.equals("ringerSilent") ? silent : step.equals("ringerVibrate") ? vibrate : normal;
        verifyRinger(audio, before);
        if (before != after) {
            audio.setRingerMode(after);
            verifyRinger(audio, after);
        }
        return before + " to " + after;
    }

    private String notificationTags() {
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        manager.createNotificationChannel(new android.app.NotificationChannel("tags", "Tags",
                android.app.NotificationManager.IMPORTANCE_LOW));
        int id = 42;
        String[] tags = {null, "null", "", "a|b"};
        try {
            for (String tag : tags) manager.notify(tag, id, new android.app.Notification.Builder(this, "tags")
                    .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Tag test").build());
            java.util.Set<String> expected = new java.util.HashSet<>(Arrays.asList(tags));
            for (String tag : new String[] {"null", null, "a|b", ""}) {
                java.util.Set<String> actual = new java.util.HashSet<>();
                for (android.service.notification.StatusBarNotification entry : manager.getActiveNotifications())
                    if (entry.getId() == id) actual.add(entry.getTag());
                must(actual.equals(expected), "wrong notification tags: " + actual);
                manager.cancel(tag, id);
                expected.remove(tag);
            }
            for (android.service.notification.StatusBarNotification entry : manager.getActiveNotifications())
                must(entry.getId() != id, "uncancelled tag");
            return "four independent tags";
        } finally {
            for (String tag : tags) manager.cancel(tag, id);
        }
    }

    // Redirect a tap before the explorer's delayed typing. Only the control should receive text.
    private void exploreFocus() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        // Keep the first target below the overlaid window title.
        form.setPadding(0, Math.round(80 * getResources().getDisplayMetrics().density), 0, 0);
        android.widget.EditText tapped = new android.widget.EditText(this);
        android.widget.EditText control = new android.widget.EditText(this);
        android.widget.EditText phone = new android.widget.EditText(this);
        tapped.setHint("Redirect");
        control.setHint("Control");
        phone.setHint("Phone");
        phone.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        // The first tap on an unfocused EditText may focus it without calling onClick.
        tapped.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP && phone.requestFocus())
                System.out.println("FOCUS redirected");
            return true;
        });
        for (android.widget.EditText field : new android.widget.EditText[]{tapped, control, phone}) {
            field.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {}
                public void afterTextChanged(android.text.Editable s) {
                    if (field != control && s.length() > 0) System.out.println("FAIL unexpected input in " + field.getHint());
                    if (field == control && s.toString().equals("שלום abc 12")) System.out.println("FOCUS control received mixed text");
                }
            });
            form.addView(field);
        }
        setContentView(form);
    }

    private String notificationChannelRemoval(boolean grouped) {
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        int id = grouped ? 45 : 44;
        String[] channels = grouped ? new String[]{"first", "second", "keep"} : new String[]{"discard", "keep"};
        if (grouped) manager.createNotificationChannelGroup(new android.app.NotificationChannelGroup("remove", "Remove"));
        try {
            for (String channel : channels) {
                android.app.NotificationChannel item = new android.app.NotificationChannel(channel, channel,
                        android.app.NotificationManager.IMPORTANCE_LOW);
                if (grouped && !channel.equals("keep")) item.setGroup("remove");
                manager.createNotificationChannel(item);
                manager.notify(channel, id, new android.app.Notification.Builder(this, channel)
                        .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(channel).build());
            }
            java.util.Set<String> tags = new java.util.HashSet<>();
            for (android.service.notification.StatusBarNotification entry : manager.getActiveNotifications())
                if (entry.getId() == id) tags.add(entry.getTag());
            must(tags.equals(new java.util.HashSet<>(Arrays.asList(channels))), "missing initial notices");
            if (grouped) {
                must(manager.getNotificationChannelGroup("remove") != null, "missing group");
                manager.deleteNotificationChannelGroup("remove");
                must(manager.getNotificationChannelGroup("remove") == null, "group still present");
            } else {
                manager.deleteNotificationChannel("discard");
            }
            for (String channel : channels)
                must((manager.getNotificationChannel(channel) != null) == channel.equals("keep"), "wrong channel " + channel);
            tags.clear();
            for (android.service.notification.StatusBarNotification entry : manager.getActiveNotifications())
                if (entry.getId() == id) tags.add(entry.getTag());
            must(tags.equals(java.util.Collections.singleton("keep")), "wrong remaining notices " + tags);
            return "removed only matching notices";
        } finally {
            for (String channel : channels) manager.cancel(channel, id);
        }
    }

    private String notificationExpiry() {
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        manager.createNotificationChannel(new android.app.NotificationChannel("expiry", "Expiry",
                android.app.NotificationManager.IMPORTANCE_LOW));
        int id = 43;
        String[] tags = {"updated", "reposted", "short"};
        android.app.Notification.Builder builder = new android.app.Notification.Builder(this, "expiry")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Expiry test");
        try {
            long started = SystemClock.uptimeMillis();
            for (String tag : tags) manager.notify(tag, id, builder.setTimeoutAfter(1200).build());
            manager.notify("updated", id, builder.setTimeoutAfter(0).build());
            manager.cancel("reposted", id);
            manager.notify("reposted", id, builder.setTimeoutAfter(0).build());
            java.util.Set<String> active = new java.util.HashSet<>();
            do {
                active.clear();
                for (android.service.notification.StatusBarNotification entry : manager.getActiveNotifications())
                    if (entry.getId() == id) active.add(entry.getTag());
                must(active.contains("updated") && active.contains("reposted"), "stale expiry: " + active);
                if (!active.contains("short")) {
                    must(SystemClock.uptimeMillis() - started >= 1200, "expired too soon");
                    return "expired only current timer";
                }
                SystemClock.sleep(50);
            } while (SystemClock.uptimeMillis() - started < 4500);
            throw new AssertionError("notification did not expire");
        } finally {
            for (String tag : tags) manager.cancel(tag, id);
        }
    }

    private void runAll(String only) {
        if ("noticeRemoval".equals(only)) check(only, only, () -> notificationChannelRemoval(false));
        if ("noticeGroup".equals(only)) check(only, only, () -> notificationChannelRemoval(true));
        if ("noticeExpiry".equals(only)) check(only, only, this::notificationExpiry);
        if ("noticeTags".equals(only)) check(only, only, this::notificationTags);
        if (only != null && Arrays.asList("ringerSilent", "ringerVibrate", "ringerRestore", "ringerAgain").contains(only))
            check(only, only, () -> ringer(only));
        check(only, "files", this::files);
        check(only, "mapped file", this::mapped);
        check(only, "atomic file", this::atomic);
        check(only, "named pipe", this::namedPipe);
        check(only, "kinds of files", this::kinds);
        check(only, "preferences", this::preferences);
        check(only, "database", this::database);
        check(only, "shared storage", this::shared);
        if (only != null) check(only, "all files", this::allFiles);  // the person has allowed it in the settings
        check(only, "operations", this::operations);
        check(only, "given folder", this::givenFolder);
        check(only, "keys type", () -> {
            StringBuilder said = new StringBuilder();
            int[] codes = {android.view.KeyEvent.KEYCODE_A, android.view.KeyEvent.KEYCODE_1, android.view.KeyEvent.KEYCODE_SPACE,
                    android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_TAB, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER};
            for (int code : codes) said.append(new android.view.KeyEvent(0, code).getUnicodeChar()).append(' ');
            said.append(new android.view.KeyEvent(0, 0, 0, android.view.KeyEvent.KEYCODE_A, 0, android.view.KeyEvent.META_SHIFT_ON).getUnicodeChar());
            must("97 49 32 10 9 10 65".contentEquals(said), "a, 1, space, enter, tab, enter and A type " + said);
            return "ok";
        });
        check(only, "search", () -> SearchActivity.check(this));
        check(only, "room", this::room);
        check(only, "own night", this::ownNight);
        check(only, "media session", () -> Playing.session(this));
        check(only, "media library", this::library);
        check(only, "sounds of Android", this::androidSounds);
        check(only, "choreographer", this::frames);
        check(only, "processor", this::processor);
        check(only, "threads", this::threads);
        check(only, "priority of threads", this::priorities);
        check(only, "memory", this::memory);
        check(only, "made anew", this::madeAnew);
        if ("missingEffects".equals(only)) check(only, only, () -> {
            expectUnavailable(new Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                    .putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, 1));
            return "cancelled without panel";
        });
        if ("missingProjection".equals(only)) check(only, only, this::missingProjection);
        check(only, "not here", this::notHere);
        check(only, "pictures", this::pictures);
        check(only, "settings", this::settings);
        if (only != null) check(only, "install", this::install);  // a person must agree (tests/box.ps1)
        check(only, "service", this::service);
        check(only, "battery", this::battery);
        check(only, "where sound goes", this::routes);
        check(only, "name of the process", this::processName);
        check(only, "speech", () -> Voices.check(this));
        check(only, "another process", () -> Far.check(this));
        check(only, "isolated services", () -> Far.checkAlone(this));
        check(only, "broadcast", this::broadcast);
        check(only, "provider", this::provider);
        check(only, "accounts", this::accounts);
        check(only, "google", this::google);
        check(only, "alarm", this::alarm);
        check(only, "work on a change", this::watcher);
        check(only, "clipboard", this::clipboard);
        check(only, "folder that is watched", this::watched);
        check(only, "notification", this::notification);
        check(only, "power", this::power);
        check(only, "telephone", this::telephone);
        check(only, "buttons", this::buttons);
        check(only, "wide", this::wide);
        check(only, "secret key", this::secretKey);
        check(only, "what it keeps", this::whatItKeeps);
        check(only, "what a key is not for", Limits::check);
        if (only != null) check(only, "keys made", () -> Kept.make(this));  // (tests/keys.ps1 looks at their files, and spoils them)
        if (only != null) check(only, "keys there", () -> Kept.there(this));
        if (only != null) check(only, "a damaged key", () -> Kept.damaged(this));
        if (only != null) check(only, "many keys", () -> Kept.many(this));
        if (only != null) check(only, "keys counted", () -> Kept.counted());
        if (only != null) check(only, "keys counted again", () -> Kept.countedAgain(this));
        if (only != null) check(only, "keys for the person", () -> Person.keysMade());
        if (only != null) check(only, "keys after another finger", () -> Person.keysAfter(true));
        if (only != null) check(only, "keys after another lock", () -> Person.keysAfter(false));
        check(only, "keys of two processes", () -> Kept.both(this));
        check(only, "a key in a wrap", () -> Kept.wrapped());
        check(only, "keys quickly", () -> Kept.quickly());
        check(only, "key pair", this::keyPair);
        check(only, "all kinds of keys", Kinds::check);
        check(only, "local network", this::localNetwork);
        check(only, "neighbours", this::neighbours);
        check(only, "turns", () -> Parts.turns(this));
        check(only, "internet", this::internet);
        check(only, "vibration", this::vibration);
        check(only, "process", this::process);
        check(only, "crash report", this::exitReason);
        check(only, "sound", this::sound);
        check(only, "tone", this::tone);
        check(only, "effects of sound", this::effects);
        check(only, "microphone", this::microphone);
        check(only, "codecs", this::codecs);
        check(only, "player", this::player);
        check(only, "player calls", this::playerCalls);
        check(only, "film sound", () -> film(false));
        check(only, "film pictures", () -> film(true));
        check(only, "voice message", this::voice);
        check(only, "graphics", this::graphics);
        check(only, "drawing threads", this::drawingThreads);
        check(only, "long program", this::longProgram);
        check(only, "old graphics", this::oldGraphics);
        check(only, "clock of the frames", this::frameClock);
        check(only, "texture view", this::texture);
        check(only, "cinema", this::cinema);
        check(only, "surface size", this::surfaceSize);
        check(only, "covered dialog", this::coveredDialog);
        check(only, "web page", this::webPage);
        check(only, "web layers", this::webLayers);
        check(only, "web drawings", this::webDrawings);
        check(only, "images", this::images);
        if (only != null) check(only, "answers", () -> Answers.tell(this));  // (long, and for a person to compare)
        check(only, "who it is", () -> Person.check(this));
        check(only, "for the eye only", this::forTheEye);
        if (only != null) check(only, "a secret screen", this::secretScreen);  // (tests/phone.ps1 takes pictures of it)
        check(only, "documents", () -> Paper.documents(this));
        if (only != null) check(only, "printing", () -> Paper.print(this));  // (needs the printer of tests/print.ps1)
        if (only != null) check(only, "what was printed", () -> Paper.show(this));
        check(only, "performance hints", this::performanceHints);
        check(only, "short waits", this::shortWaits);
        check(only, "where it is", this::whereItIs);
        check(only, "what a phone says", this::whatAPhoneSays);
        check(only, "shared libraries", this::sharedLibraries);
        check(only, "android itself", this::androidItself);
        check(only, "camera", () -> camera(false));
        check(only, "front camera", () -> camera(true));
        check(only, "camera film", this::cameraFilm);
        check(only, "old camera", this::oldCamera);
        check(only, "compiled numbers", this::compiledNumbers);
        check(only, "newer manifest", this::newerManifest);
        check(only, "own language", this::ownLanguage);  // (the last one: it stays for the next run)
    }

    // ---------------------------------------------------------------- the phone's own
    /** An app changes the volume, and no other setting. */
    private String settings() throws Exception {
        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        int before = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC), other = before > 5 ? 3 : 9;
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, other, 0);
        int now = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, before, 0);
        must(now == other && audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == before,
                "the volume is " + now + " and not " + other);
        must(!android.provider.Settings.System.canWrite(this), "it may change settings");
        String own = android.provider.Settings.Secure.getString(getContentResolver(), "android_id");
        must(own != null && own.matches("[0-9a-f]{16}") && !own.equals("0123456789abcdef"), "its number is " + own);
        try {
            android.provider.Settings.System.putInt(getContentResolver(), "screen_off_timeout", 1000);
        } catch (SecurityException e) {
            return "volume " + before + " to " + other + " and back";
        }
        throw new AssertionError("it changed a setting");
    }

    /** Another app is installed, as stores do it. */
    private String install() throws Exception {
        android.content.pm.PackageInstaller installer = getPackageManager().getPackageInstaller();
        int id = installer.createSession(new android.content.pm.PackageInstaller.SessionParams(
                android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL));
        java.util.concurrent.CompletableFuture<Intent> end = new java.util.concurrent.CompletableFuture<>();
        android.content.BroadcastReceiver receiver = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context context, Intent intent) {
                end.complete(intent);
            }
        };
        registerReceiver(receiver, new android.content.IntentFilter("org.example.checks.INSTALLED"), RECEIVER_NOT_EXPORTED);
        try (android.content.pm.PackageInstaller.Session session = installer.openSession(id)) {
            File apk = new File("/storage/emulated/0/Download/hello.apk");
            try (java.io.OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                Files.copy(apk.toPath(), out);
                session.fsync(out);
            }
            session.commit(android.app.PendingIntent.getBroadcast(this, id, new Intent("org.example.checks.INSTALLED")
                    .setPackage(getPackageName()), android.app.PendingIntent.FLAG_MUTABLE).getIntentSender());
            Intent said = end.get(90, java.util.concurrent.TimeUnit.SECONDS);
            int status = said.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -100);
            must(status == android.content.pm.PackageInstaller.STATUS_SUCCESS, "status " + status + ", "
                    + said.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE));
        } finally {
            unregisterReceiver(receiver);
        }
        return "version " + getPackageManager().getPackageInfo("org.example.hello", 0).versionName;
    }

    // ---------------------------------------------------------------- storage
    private String files() throws Exception {
        File file = new File(getFilesDir(), "שלום עולם.bin"), other = new File(getFilesDir(), "b/c/d");
        byte[] data = new byte[3_000_001];
        new Random(7).nextBytes(data);
        Files.write(file.toPath(), data);
        must(Arrays.equals(Files.readAllBytes(file.toPath()), data), "other bytes");
        must(other.mkdirs() || other.isDirectory(), "no folder");
        File to = new File(other, "moved");
        must(file.renameTo(to), "not moved");
        must(!file.exists() && to.length() == data.length, "not there");
        must(to.setLastModified(1_600_000_000_000L), "no time");
        must(to.lastModified() == 1_600_000_000_000L, "another time: " + to.lastModified());
        must(to.delete(), "not deleted");
        for (int i = 0; i < 300; i++) Files.write(new File(other, "f" + i).toPath(), new byte[i]);
        must(other.list().length == 300, "files: " + other.list().length);
        for (File f : other.listFiles()) must(f.delete(), "not deleted: " + f);
        return "ok";
    }

    /** A picture that this app gives to the shared folder through MediaStore. */
    private String library() throws Exception {
        android.content.ContentResolver all = getContentResolver();
        android.net.Uri pictures = android.provider.MediaStore.Images.Media.getContentUri("external_primary");
        java.util.concurrent.CountDownLatch told = new java.util.concurrent.CountDownLatch(1);
        android.database.ContentObserver observer = new android.database.ContentObserver(new android.os.Handler(android.os.Looper.getMainLooper())) {
            @Override public void onChange(boolean self, android.net.Uri uri) {
                told.countDown();
            }
        };
        all.registerContentObserver(pictures, true, observer);
        String name = "checks " + System.nanoTime() + " \u05e9.png";
        android.content.ContentValues say = new android.content.ContentValues();
        say.put("_display_name", name);
        say.put("mime_type", "image/png");
        say.put("relative_path", "Pictures/Checks");
        say.put("is_pending", 1);
        android.net.Uri one = all.insert(pictures, say);
        must(one != null, "not inserted");
        String mine = "_display_name=?";
        String[] value = {name};
        android.graphics.Bitmap picture = android.graphics.Bitmap.createBitmap(120, 80, android.graphics.Bitmap.Config.ARGB_8888);
        picture.eraseColor(0xFF2060A0);
        try (java.io.OutputStream out = all.openOutputStream(one)) {
            must(picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out), "not written");
        }
        try (android.database.Cursor c = all.query(pictures, null, mine, value, null)) {
            must(c.getCount() == 0, "seen before it is ready");
        }
        say.clear();
        say.put("is_pending", 0);
        must(all.update(one, say, null, null) == 1, "not published");
        must(told.await(5, TimeUnit.SECONDS), "nobody was told");
        String path;
        try (android.database.Cursor c = all.query(pictures, new String[] {"_id", "width", "height", "_size", "bucket_display_name",
                "relative_path", "_data", "mime_type", "owner_package_name"}, mine, value, "date_added DESC")) {
            must(c.moveToFirst() && c.getCount() == 1, "found: " + c.getCount());
            must(c.getInt(1) == 120 && c.getInt(2) == 80, "size " + c.getInt(1) + "x" + c.getInt(2));
            must(c.getInt(3) > 0 && c.getString(4).equals("Checks") && c.getString(5).equals("Pictures/Checks/"), c.getString(5));
            must(c.getString(7).equals("image/png") && getPackageName().equals(c.getString(8)), "it is " + c.getString(7) + " of " + c.getString(8));
            path = c.getString(6);
        }
        must("image/png".equals(all.getType(one)), "type " + all.getType(one));
        android.graphics.Bitmap small = all.loadThumbnail(one, new android.util.Size(48, 48), null);
        must(small.getWidth() <= 60 && small.getPixel(small.getWidth() / 2, small.getHeight() / 2) == 0xFF2060A0, "another small picture");
        // What nobody gave this app it does not see: there is no permission for it.
        File other = new File("/storage/emulated/0/Pictures/checks-other-" + System.nanoTime() + ".png");
        Files.copy(new File(path).toPath(), other.toPath());
        SystemClock.sleep(1200);
        try (android.database.Cursor c = all.query(pictures, null, mine, new String[] {other.getName()}, null)) {
            must(c.getCount() == 0, "it sees what is not its own");
        }
        must(other.delete(), "not deleted");
        say.clear();
        say.put("_display_name", "new " + name);
        must(all.update(one, say, null, null) == 1 && !new File(path).exists(), "not renamed");
        try (java.io.InputStream in = all.openInputStream(one)) {
            must(android.graphics.BitmapFactory.decodeStream(in).getHeight() == 80, "another picture");
        }
        must(android.provider.MediaStore.createDeleteRequest(all, Arrays.asList(one)) != null, "no way to ask");
        must(android.provider.MediaStore.getVersion(this) != null, "no version");
        must(all.delete(one, null, null) == 1, "not deleted");
        File folder = new File(path).getParentFile();
        String[] left = folder.exists() ? folder.list() : new String[0];
        must(left != null && left.length == 0, "left: " + Arrays.toString(left));
        all.unregisterContentObserver(observer);
        for (android.net.Uri uri : new android.net.Uri[] {android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, android.provider.MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI,
                android.provider.MediaStore.Audio.Artists.EXTERNAL_CONTENT_URI, android.provider.MediaStore.Audio.Media.INTERNAL_CONTENT_URI,
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, android.provider.MediaStore.Files.getContentUri("external")}) {
            try (android.database.Cursor c = all.query(uri, null, null, null, null)) {
                must(c != null, "nothing at " + uri);
            }
        }
        return "ok";
    }

    /** Pictures come one after the other, as the screen shows them. */
    private String frames() throws Exception {
        java.util.concurrent.CountDownLatch left = new java.util.concurrent.CountDownLatch(30);
        long start = SystemClock.uptimeMillis();
        android.view.Choreographer.FrameCallback[] next = new android.view.Choreographer.FrameCallback[1];
        next[0] = time -> {
            left.countDown();
            if (left.getCount() > 0) android.view.Choreographer.getInstance().postFrameCallback(next[0]);
        };
        runOnUiThread(() -> android.view.Choreographer.getInstance().postFrameCallback(next[0]));
        must(left.await(10, TimeUnit.SECONDS), "only " + (30 - left.getCount()) + " pictures");
        long took = SystemClock.uptimeMillis() - start;
        must(took > 350, "30 pictures in " + took + " ms");
        return "30 in " + took + " ms";
    }

    private String mapped() throws Exception {
        File file = new File(getCacheDir(), "map");
        try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
            f.setLength(1 << 20);
            ByteBuffer map = f.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 1 << 20);
            map.putLong(70_000, 0x1122334455667788L);
            f.seek(70_000);
            must(f.readLong() == 0x1122334455667788L, "the file does not see it");
            f.seek(80_000);
            f.writeInt(42);
            must(map.getInt(80_000) == 42, "the memory does not see it");
        }
        must(file.delete(), "not deleted");
        return "ok";
    }

    private String namedPipe() throws Exception {
        File file = new File(getCacheDir(), "pipe");
        file.delete();
        android.system.Os.mkfifo(file.getPath(), 0600);
        must(android.system.OsConstants.S_ISFIFO(android.system.Os.stat(file.getPath()).st_mode), "not a pipe");
        Thread writer = new Thread(() -> {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(new byte[200_000]);
            } catch (java.io.IOException e) {
                e.printStackTrace();
            }
        });
        writer.start();
        int size = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] part = new byte[5000];
            for (int n; (n = in.read(part)) > 0;) size += n;
        }
        must(size == 200_000, "read " + size);
        must(file.delete(), "not deleted");
        return "ok";
    }

    /** Aegis keeps its codes so: what is read back is as long as available() says. */
    private String atomic() throws Exception {
        byte[] data = "{\"codes\": \"\u05e9\u05dc\u05d5\u05dd\"}".getBytes("UTF-8");
        android.util.AtomicFile file = new android.util.AtomicFile(new File(getFilesDir(), "atomic.json"));
        String before = file.getBaseFile().exists() ? new String(file.readFully(), "UTF-8") : "none";  // (of the run before)
        must(before.equals("none") || before.equals(new String(data, "UTF-8")), "before: " + before);
        java.io.FileOutputStream out = file.startWrite();
        out.write(data);
        file.finishWrite(out);
        must(Arrays.equals(file.readFully(), data), "read back: " + new String(file.readFully(), "UTF-8"));
        try (java.io.FileInputStream in = file.openRead()) {
            must(in.available() == data.length, in.available() + " of " + data.length);
            must(in.read(new byte[5]) == 5 && in.available() == data.length - 5, "after five " + in.available());
        }
        return data.length + " bytes, " + (before.equals("none") ? "the first time" : "and those of the run before");
    }

    private String kinds() {
        android.webkit.MimeTypeMap map = android.webkit.MimeTypeMap.getSingleton();
        must("image/png".equals(map.getMimeTypeFromExtension("png")), "png: " + map.getMimeTypeFromExtension("png"));
        must("pdf".equals(map.getExtensionFromMimeType("application/pdf")), "no pdf");
        must(String.valueOf(System.getProperty("http.agent")).startsWith("Dalvik/"), "agent: " + System.getProperty("http.agent"));
        return System.getProperty("http.agent");
    }

    private String preferences() {
        SharedPreferences p = getSharedPreferences("p", MODE_PRIVATE);
        int runs = p.getInt("runs", 0);
        must(p.edit().putInt("runs", runs + 1).putString("שם", "ערך").commit(), "not saved");
        return "run " + (runs + 1);
    }

    private String database() {
        SQLiteDatabase db = openOrCreateDatabase("d", MODE_ENABLE_WRITE_AHEAD_LOGGING, null);
        db.execSQL("create table if not exists t (id integer primary key, name text)");
        db.execSQL("create virtual table if not exists f using fts4(words)");
        db.delete("t", null, null);
        db.beginTransaction();
        for (int i = 0; i < 2000; i++) {
            ContentValues v = new ContentValues();
            v.put("name", "שורה " + i);
            db.insertOrThrow("t", null, v);
        }
        db.setTransactionSuccessful();
        db.endTransaction();
        try (Cursor c = db.rawQuery("select count(*), max(name) from t where name like 'שורה%'", null)) {
            must(c.moveToFirst() && c.getInt(0) == 2000, "rows");
        }
        db.close();
        return "ok";
    }

    private static long freeFor(File folder) {
        return new android.os.StatFs(folder.getPath()).getAvailableBytes();
    }

    private String shared() throws Exception {
        // An app of today has no storage as of old, and sees all files only when the person said so in the settings.
        must(!Environment.isExternalStorageLegacy(), "storage as before Android 10");
        boolean may = checkSelfPermission("android.permission.MANAGE_EXTERNAL_STORAGE") == PackageManager.PERMISSION_GRANTED;
        must(Environment.isExternalStorageManager() == may, "all files: " + !may + ", and its permission: " + may);
        File own = getExternalFilesDir(null);
        must(own != null && (own.isDirectory() || own.mkdirs()), "no folder: " + own);
        Files.write(new File(own, "a").toPath(), new byte[9]);
        long all = own.getTotalSpace(), free = own.getUsableSpace();
        must(all > 0 && free > 0 && free <= all, free + " bytes free of " + all);
        must(getFilesDir().getTotalSpace() == all, "another disk inside: " + getFilesDir().getTotalSpace());
        must(!new File("/data/no such folder").exists() && new File("/data/no such folder").getTotalSpace() == 0, "a disk of nothing");
        // What is free gets less by what is written, and is so again without it.  (Others write too: a quarter may be theirs.)
        File large = new File(getFilesDir(), "large");
        long size = 256L << 20, before = freeFor(getFilesDir());
        byte[] piece = new byte[1 << 20];
        new java.util.Random(1).nextBytes(piece);
        try (FileOutputStream out = new FileOutputStream(large)) {
            for (long n = 0; n < size; n += piece.length) out.write(piece);
            out.getFD().sync();
        }
        long with = freeFor(getFilesDir());
        must(large.delete(), "the file stays");
        long after = freeFor(getFilesDir());
        must(Math.abs(before - with - size) < size / 4 && Math.abs(after - with - size) < size / 4,
                size + " bytes were written: " + before + " free before, " + with + " with them, " + after + " without");
        return Environment.getExternalStorageState() + " " + own + " a disk of " + all + " bytes, " + after + " free for apps";
    }

    /** What an app may do besides its permissions is one answer, however it asks. */
    private String operations() throws Exception {
        android.app.AppOpsManager all = getSystemService(android.app.AppOpsManager.class);
        int uid = android.os.Process.myUid(), allowed = android.app.AppOpsManager.MODE_ALLOWED;
        StringBuilder said = new StringBuilder();
        for (String[] one : new String[][] {{"android:camera", "android.permission.CAMERA"}, {"android:fine_location", "android.permission.ACCESS_FINE_LOCATION"},
                {"android:read_contacts", "android.permission.READ_CONTACTS"}, {"android:picture_in_picture", null}}) {
            boolean may = one[1] == null || checkSelfPermission(one[1]) == PackageManager.PERMISSION_GRANTED;
            int check = all.unsafeCheckOpNoThrow(one[0], uid, getPackageName()), note = all.noteOpNoThrow(one[0], uid, getPackageName(), null, "a check"),
                    start = all.startOpNoThrow(one[0], uid, getPackageName(), null, "a check");
            if (start == allowed) all.finishOp(one[0], uid, getPackageName(), null);
            must((check == allowed) == may && note == check && start == check, one[0] + ": " + check + ", noted " + note + ", started " + start + ", its permission: " + may);
            said.append(one[0].substring(8)).append(' ').append(check).append(", ");
        }
        int mock = all.unsafeCheckOpNoThrow("android:mock_location", uid, getPackageName());
        must(mock != allowed, "every app may invent where the phone is");
        return said + "mock_location " + mock;
    }

    /** An app of files or backups, after the person let it see all files. */
    private String allFiles() throws Exception {
        String name = "android.permission.MANAGE_EXTERNAL_STORAGE";
        int raw = getSystemService(android.app.AppOpsManager.class).unsafeCheckOpNoThrow("android:manage_external_storage", android.os.Process.myUid(), getPackageName());
        String how = "the operation " + raw + ", asked by itself " + checkSelfPermission(name) + ", by number "
                + checkPermission(name, android.os.Process.myPid(), android.os.Process.myUid()) + ", by name " + getPackageManager().checkPermission(name, getPackageName());
        must(Environment.isExternalStorageManager(), "not all files: " + how);
        File folder = new File(Environment.getExternalStorageDirectory(), "Backups of checks"), file = new File(folder, "a.bin");
        must(folder.isDirectory() || folder.mkdirs(), "no folder " + folder);
        Files.write(file.toPath(), new byte[9]);
        must(Files.readAllBytes(file.toPath()).length == 9 && Arrays.asList(folder.list()).contains("a.bin"), "what was written is not there");
        must(file.delete() && folder.delete(), "it stays");
        return how;
    }

    /** What games look at to choose how much to draw. */
    private String processor() throws Exception {
        int count = 0;
        String name = null, abilities = null;
        for (String line : Files.readAllLines(new File("/proc/cpuinfo").toPath())) {
            if (line.startsWith("processor")) count++;
            if (line.startsWith("model name")) name = line.substring(line.indexOf(':') + 1).trim();
            if (line.startsWith("flags")) abilities = line + " ";
        }
        int here = Runtime.getRuntime().availableProcessors();
        must(count == here, count + " processors in cpuinfo, " + here + " for Java");
        must(name != null && !name.isEmpty(), "no name");
        for (String one : new String[] {"sse2", "ssse3", "sse4_1", "sse4_2", "popcnt"}) {  // (what every x86-64 Android has)
            must(abilities != null && abilities.contains(" " + one + " "), one + " is not in " + abilities);
        }
        String[] folders = new File("/sys/devices/system/cpu").list((folder, one) -> one.matches("cpu[0-9]+"));
        must(folders != null && folders.length == here, "folders: " + java.util.Arrays.toString(folders));
        File most = new File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq");
        String speed = most.exists() ? new String(Files.readAllBytes(most.toPath())).trim() : "not told";
        must(speed.equals("not told") || Long.parseLong(speed) > 500_000, "a speed of " + speed);
        java.util.List<String> disks = Files.readAllLines(new File("/proc/mounts").toPath());
        must(disks.equals(Files.readAllLines(new File("/proc/self/mounts").toPath())), "other disks for itself");
        boolean top = false;
        for (String line : disks) {
            must(line.matches("\\S+ /\\S* \\S+ r[ow]\\S* \\d+ \\d+"), "a disk: " + line);
            top |= line.split(" ")[1].equals("/");
        }
        must(top, "no disk at /: " + disks);
        String sum = null, pages = new String(Files.readAllBytes(new File("/proc/self/smaps").toPath()));
        for (String line : Files.readAllLines(new File("/proc/self/smaps_rollup").toPath())) if (line.startsWith("Rss:")) sum = line;
        must(sum != null && pages.contains("libc.so") && pages.contains("VmFlags: rd ex"), "smaps");
        return count + " x " + name + ", " + speed + " kHz, " + sum;
    }

    private String priorities() throws Exception {
        int mine = android.os.Process.getThreadPriority(android.os.Process.myTid());
        int[] said = new int[4];
        java.util.concurrent.CountDownLatch set = new java.util.concurrent.CountDownLatch(1), read = new java.util.concurrent.CountDownLatch(1);
        Thread one = new Thread(() -> {
            said[0] = android.os.Process.myTid();
            android.os.Process.setThreadPriority(5);
            said[1] = android.os.Process.getThreadPriority(said[0]);
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            said[2] = android.os.Process.getThreadPriority(said[0]);
            set.countDown();
            try {
                read.await();
            } catch (InterruptedException e) {
                said[3] = 1;
            }
        });
        one.start();
        set.await();
        int seen = android.os.Process.getThreadPriority(said[0]);
        read.countDown();
        one.join();
        must(said[1] == 5 && said[2] == 10 && seen == 10 && said[3] == 0, java.util.Arrays.toString(said) + ", from outside " + seen);
        must(android.os.Process.getThreadPriority(android.os.Process.myTid()) == mine, "the priority of another thread changed too");
        try {
            android.os.Process.setThreadPriority(0x3FFFFFF0, 5);
            must(false, "a thread that does not exist has a priority");
        } catch (IllegalArgumentException e) {
            // so it is
        }
        return "mine " + mine + ", 5, 10";
    }

    // ---------------------------------------------------------------- load
    private String threads() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(64);
        Future<?>[] all = new Future<?>[2000];
        long[] sum = new long[1];
        for (int i = 0; i < all.length; i++) {
            int n = i;
            all[i] = pool.submit(() -> {
                synchronized (sum) {
                    sum[0] += n;
                }
                Thread.sleep(1);
                return null;
            });
        }
        for (Future<?> f : all) f.get(20, TimeUnit.SECONDS);
        pool.shutdown();
        must(sum[0] == 1999000, "sum " + sum[0]);
        return "ok";
    }

    private String memory() {
        long most = Runtime.getRuntime().maxMemory();
        int rounds = 0;
        for (long total = 0; total < 3 * most && rounds < 3000; rounds++) {
            byte[] block = new byte[1 << 20];
            block[rounds] = 1;
            total += block.length;
        }
        android.os.Debug.MemoryInfo[] all = getSystemService(android.app.ActivityManager.class)
                .getProcessMemoryInfo(new int[] {android.os.Process.myPid()});
        must(all.length == 1 && all[0].getTotalPss() > 20_000 && all[0].getTotalPss() < 8_000_000,
                all.length + " processes, " + (all.length == 0 ? 0 : all[0].getTotalPss()) + " KB");
        android.os.Debug.MemoryInfo mine = new android.os.Debug.MemoryInfo();
        android.os.Debug.getMemoryInfo(mine);
        must(mine.getTotalPss() > 20_000 && mine.getTotalPss() < 8_000_000, "of its own pages " + mine.getTotalPss() + " KB");
        return (most >> 20) + " MB, " + rounds + " rounds, " + all[0].getTotalPss() + " KB in all";
    }

    /** Some apps make their screen anew from its own onResume. */
    private String madeAnew() throws Exception {
        AgainActivity.sMade = AgainActivity.sResumed = AgainActivity.sKept = 0;
        AgainActivity.sLast = new java.util.concurrent.CompletableFuture<>();
        runOnUiThread(() -> startActivity(new Intent(this, AgainActivity.class)));
        AgainActivity last = get(AgainActivity.sLast, "the new screen");
        String said = AgainActivity.sMade + " made, " + AgainActivity.sResumed + " resumed, " + AgainActivity.sKept + " with what was kept";
        runOnUiThread(last::finish);
        must(said.equals("2 made, 2 resumed, 1 with what was kept"), said);
        return said;
    }

    private java.util.concurrent.CompletableFuture<Boolean> mUnavailable;

    private void expectUnavailable(Intent intent) throws Exception {
        must(getPackageManager().resolveActivity(intent, 0) == null, "unexpected handler for " + intent);
        mUnavailable = new java.util.concurrent.CompletableFuture<>();
        onScreen(() -> { startActivityForResult(intent, 76); return null; });
        agree(mUnavailable);
        must(get(mUnavailable, "cancellation"), "expected cancellation without data");
    }

    private String missingProjection() throws Exception {
        android.media.projection.MediaProjectionManager manager =
                getSystemService(android.media.projection.MediaProjectionManager.class);
        expectUnavailable(manager.createScreenCaptureIntent());
        boolean rejected = onScreen(() -> {
            try {
                startActivity(new Intent().setClassName("com.android.systemui", "com.android.systemui.MissingActivity"));
                return false;
            } catch (android.content.ActivityNotFoundException expected) {
                return true;
            }
        });
        must(rejected, "unrelated missing component was handled");
        return "cancelled without token";
    }

    /** What every phone has and this one does not: the app hears "no", as if the person had left that screen. */
    private String notHere() throws Exception {
        Intent pick = new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE);
        must(getPackageManager().resolveActivity(pick, 0) == null, "it says that there is a question about Bluetooth");
        mGiven = new java.util.concurrent.CompletableFuture<>();
        runOnUiThread(() -> startActivityForResult(pick, 77));
        agree(mGiven);
        int code = get(mGiven, "an answer");
        must(code == RESULT_CANCELED, "the answer is " + code);
        // And these are here.
        String[][] parts = {{"engine.contacts", Intent.ACTION_PICK, "vnd.android.cursor.dir/phone_v2"}, {"engine.calendar", Intent.ACTION_INSERT, "vnd.android.cursor.dir/event"}};
        for (String[] part : parts) {
            android.content.pm.ResolveInfo opens = getPackageManager().resolveActivity(new Intent(part[1]).setType(part[2]), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            must(opens != null && opens.activityInfo.packageName.equals(part[0]), part[1] + " of " + part[2] + " is for " + opens);
        }
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo found = getPackageManager().resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        must(found != null && found.activityInfo.packageName.equals("engine.home"), "the home screen is " + found);
        return "ok";
    }

    /** What a clock and an app of messages begin with, and the list where the person chooses another sound. */
    private String androidSounds() throws Exception {
        int[] types = {android.media.RingtoneManager.TYPE_RINGTONE, android.media.RingtoneManager.TYPE_NOTIFICATION, android.media.RingtoneManager.TYPE_ALARM};
        StringBuilder all = new StringBuilder();
        for (int type : types) {
            android.media.RingtoneManager list = new android.media.RingtoneManager((android.content.Context) this);
            list.setType(type);
            android.database.Cursor sounds = list.getCursor();
            must(sounds.getCount() > 5, "sounds of type " + type + ": " + sounds.getCount());
            android.net.Uri usual = android.media.RingtoneManager.getActualDefaultRingtoneUri(this, type);
            must(usual != null && list.getRingtonePosition(usual) >= 0, "type " + type + " begins with " + usual);
            android.media.MediaPlayer player = new android.media.MediaPlayer();
            player.setDataSource(this, android.media.RingtoneManager.getDefaultUri(type));  // as clocks do
            player.prepare();
            must(player.getDuration() > 100, "it lasts " + player.getDuration() + " ms");
            player.release();
            all.append(' ').append(sounds.getCount()).append(' ').append(android.media.RingtoneManager.getRingtone(this, usual).getTitle(this)).append(',');
        }
        android.media.RingtoneManager alarms = new android.media.RingtoneManager((android.content.Context) this);
        alarms.setType(android.media.RingtoneManager.TYPE_ALARM);
        alarms.getCursor();
        android.net.Uri before = alarms.getRingtoneUri(2);
        Intent pick = new Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE,
                android.media.RingtoneManager.TYPE_ALARM).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, before);
        must(getPackageManager().resolveActivity(pick, 0) != null, "nothing shows the list");
        mFolder = new java.util.concurrent.CompletableFuture<>();
        runOnUiThread(() -> startActivityForResult(pick, 78));
        agree(mFolder);
        Intent chosen = get(mFolder, "a sound");
        android.net.Uri now = chosen == null ? null : chosen.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI, android.net.Uri.class);
        must(now != null && now.buildUpon().clearQuery().build().equals(before.buildUpon().clearQuery().build()), "chosen: " + now + ", not " + before);
        return all.append(" and one is chosen").toString().trim();
    }

    /** The person presses the first button of each question until there is an answer. */
    private void agree(java.util.concurrent.CompletableFuture<?> answer) throws Exception {
        for (int i = 0; i < 40 && !answer.isDone(); i++) {
            SystemClock.sleep(250);
            onScreen(() -> {
                for (android.view.View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                    android.view.View ok = root.findViewById(android.R.id.button1);
                    if (ok != null && ok.isShown()) ok.performClick();
                }
                return null;
            });
        }
    }

    /** An app asks for one folder of the shared storage, as recorders and galleries do, gets this one and no other. */
    private String givenFolder() throws Exception {
        String storage = "com.android.externalstorage.documents";
        android.net.Uri all = android.provider.DocumentsContract.buildTreeDocumentUri(storage, "primary:"),
                music = android.provider.DocumentsContract.buildTreeDocumentUri(storage, "primary:Music");
        mFolder = new java.util.concurrent.CompletableFuture<>();
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                android.provider.DocumentsContract.buildDocumentUriUsingTree(all, "primary:Music"));
        runOnUiThread(() -> startActivityForResult(pick, 78));
        agree(mFolder);
        Intent given = get(mFolder, "a folder");
        must(given != null && music.equals(given.getData()), "the folder is " + given);
        android.content.ContentResolver files = getContentResolver();
        files.takePersistableUriPermission(music, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        must(files.getPersistedUriPermissions().stream().anyMatch(one -> one.getUri().equals(music) && one.isWritePermission()), "it was not kept");
        android.net.Uri folder = android.provider.DocumentsContract.buildDocumentUriUsingTree(music, "primary:Music");
        must(android.provider.DocumentsContract.isDocumentUri(this, folder), "it is no document");
        android.net.Uri made = android.provider.DocumentsContract.createDocument(files, folder, "text/plain", "given.txt");
        try (java.io.OutputStream out = files.openOutputStream(made)) {
            out.write(65);
        }
        java.io.File file = new java.io.File(android.os.Environment.getExternalStoragePublicDirectory("Music"), "given.txt");
        must(file.length() == 1, "the file has " + file.length() + " bytes");
        int seen = 0;
        try (android.database.Cursor c = files.query(android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(music, "primary:Music"),
                new String[] {"document_id"}, null, null, null)) {
            while (c.moveToNext()) if (c.getString(0).equals("primary:Music/given.txt")) seen++;
        }
        must(seen == 1, "the list has it " + seen + " times");
        must(android.provider.DocumentsContract.deleteDocument(files, made) && !file.exists(), "it was not deleted");
        for (String other : new String[] {"primary:Movies", "primary:Music2", "primary:", "primary:Music/../Movies"}) {
            try (android.database.Cursor c = files.query(android.provider.DocumentsContract.buildDocumentUriUsingTree(
                    android.provider.DocumentsContract.buildTreeDocumentUri(storage, other), other), null, null, null, null)) {
                must(c == null, "nobody gave " + other + ", and it is open");  // (null: there is no such document)
            } catch (SecurityException e) {
                // As on a phone.
            }
        }
        files.releasePersistableUriPermission(music, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        return "Music, and nothing else";
    }

    private java.util.concurrent.CompletableFuture<Integer> mGiven;
    private java.util.concurrent.CompletableFuture<Intent> mFolder;

    @Override protected void onActivityResult(int request, int code, Intent data) {
        if (request == 79) {  // (tests/phone.ps1 allows it a while after the settings have come)
            boolean may = android.os.Environment.isExternalStorageManager();
            say((may && mSettings == 1 ? "PASS" : "FAIL") + " settings: the answer comes when they are left, allowed " + may, Color.BLACK);
            mSettings = 0;
            mList.postDelayed(() -> {
                mSettings = 2;
                startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
            }, 1500);
            return;
        }
        if (Photos.is(request)) {
            Photos.taken(this, request, code, data);
            return;
        }
        if (request == People.PICKED) {
            People.picked(this, code, data);
            return;
        }
        if (request == Admin.ASKED && mAdminAsked < Admin.NONE.length) {
            mAdmin += Admin.refused(this, mAdminAsked, code);
            Admin.ask(this, ++mAdminAsked);
            return;
        }
        if (request == Admin.ASKED) {
            mAdmin += Admin.after(this, code);
            Admin.leave(this);
            mList.postDelayed(() -> {  // (it hears of it on this thread too)
                mAdmin += Admin.left(this);
                say(mAdmin.isEmpty() ? "PASS admin: locks the screen until it leaves" : "FAIL admin: " + mAdmin, Color.BLACK);
            }, 1500);
            return;
        }
        if (request == Person.REQUEST) Person.answered(code);
        else if (request == 78) mFolder.complete(code == RESULT_OK ? data : null);
        else if (request == 76) mUnavailable.complete(code == RESULT_CANCELED && data == null);
        else if (request == 77) mGiven.complete(code); else super.onActivityResult(request, code, data);
    }

    private String pictures() {
        Bitmap b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.RED);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(40);
        c.drawText("שלום 😀", 10, 100, p);
        for (Bitmap.CompressFormat f : new Bitmap.CompressFormat[] {Bitmap.CompressFormat.PNG,
                Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.WEBP_LOSSY}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            must(b.compress(f, 90, out), "not written: " + f);
            Bitmap back = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size());
            must(back != null && back.getWidth() == 300, "not read: " + f);
            must(Color.red(back.getPixel(290, 190)) > 245, "another colour: " + f);
        }
        return "ok";
    }

    private String processName() throws Exception {
        String line = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("/proc/self/cmdline")), "UTF-8").trim();
        must(line.equals(getPackageName()), "the command line is " + line);
        must(android.app.Application.getProcessName().equals(line), "another name: " + android.app.Application.getProcessName());
        return line;
    }

    private String battery() {
        Intent now = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        must(now != null, "it is not known");
        int level = now.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1), most = now.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1);
        int status = now.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1), plugged = now.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, -1);
        must(level >= 0 && level <= most && most == 100, level + " of " + most);
        must(status >= 2 && status <= 5 && plugged >= 0, "status " + status + ", plugged " + plugged);
        android.os.BatteryManager manager = getSystemService(android.os.BatteryManager.class);
        int same = manager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
        must(Math.abs(same - level) <= 1, "another level: " + same);
        must(manager.getIntProperty(77) == Integer.MIN_VALUE, "a property that is none");
        return level + "%";
    }

    /** Both routers of Android, as video players and buttons for casting use them. */
    private String routes() throws Exception {
        android.media.MediaRouter old = getSystemService(android.media.MediaRouter.class);
        android.media.MediaRouter.RouteInfo one = old.getSelectedRoute(android.media.MediaRouter.ROUTE_TYPE_LIVE_VIDEO);
        must(one != null && one == old.getDefaultRoute(), "the old router has " + one);
        must(one.getPresentationDisplay() == null, "there is another screen");

        android.media.MediaRouter2 router = android.media.MediaRouter2.getInstance(this);
        android.media.MediaRouter2.RoutingController system = router.getSystemController();
        java.util.List<android.media.MediaRoute2Info> selected = system.getSelectedRoutes();
        must(selected.size() == 1 && selected.get(0).isSystemRoute(), "selected: " + selected);
        must(selected.get(0).getFeatures().contains(android.media.MediaRoute2Info.FEATURE_LIVE_AUDIO), "it has no sound");

        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        int before = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC), other = before > 5 ? before - 1 : before + 1;
        CountDownLatch heard = new CountDownLatch(1);
        android.media.MediaRouter2.ControllerCallback told = new android.media.MediaRouter2.ControllerCallback() {
            // (Android tells of the place first, and then of what plays there: the first call may have the old volume.)
            @Override public void onControllerUpdated(android.media.MediaRouter2.RoutingController c) {
                if (c.getVolume() == other) heard.countDown();
            }
        };
        android.media.MediaRouter2.RouteCallback seen = new android.media.MediaRouter2.RouteCallback() {};
        router.registerControllerCallback(Runnable::run, told);
        router.registerRouteCallback(Runnable::run, seen, new android.media.RouteDiscoveryPreference.Builder(
                java.util.List.of(android.media.MediaRoute2Info.FEATURE_LIVE_AUDIO), false).build());
        try {
            system.setVolume(other);
            must(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == other, "the volume stays");
            must(heard.await(5, TimeUnit.SECONDS), "nobody hears of the volume, which is " + system.getVolume());
            must(system.getVolume() == other, "the router has another volume: " + system.getVolume());
        } finally {
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, before, 0);
            router.unregisterRouteCallback(seen);
            router.unregisterControllerCallback(told);
        }
        return selected.get(0).getName() + ", " + router.getRoutes().size() + " in the list";
    }

    // ---------------------------------------------------------------- parts of an app
    private String service() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        int[] result = new int[1];
        ServiceConnection link = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                result[0] = ((Parts.Helper.Link) service).twice(21);
                done.countDown();
            }

            @Override public void onServiceDisconnected(ComponentName name) {}
        };
        must(bindService(new Intent(this, Parts.Helper.class), link, BIND_AUTO_CREATE), "not found");
        must(done.await(10, TimeUnit.SECONDS), "not bound");
        unbindService(link);
        must(result[0] == 42, "another answer");
        startService(new Intent(this, Parts.Helper.class));
        must(Parts.STARTED.await(10, TimeUnit.SECONDS), "not started");
        must(!runs(Parts.Steady.class), "a service runs that nobody started");
        startService(new Intent(this, Parts.Steady.class));
        must(runs(Parts.Steady.class), "not among the services that run");
        must(stopService(new Intent(this, Parts.Steady.class)), "not stopped");
        must(!runs(Parts.Steady.class), "still among the services that run");
        return "ok";
    }

    /** As apps ask whether their own service works. */
    private boolean runs(Class<?> service) {
        for (android.app.ActivityManager.RunningServiceInfo one : getSystemService(android.app.ActivityManager.class).getRunningServices(100)) {
            if (one.service.getClassName().equals(service.getName())) {
                must(one.started && one.pid > 0 && one.uid == android.os.Process.myUid() && one.process != null, "facts of a service");
                return true;
            }
        }
        return false;
    }

    private String broadcast() throws Exception {
        sendBroadcast(new Intent("hear").setClass(this, Parts.Listener.class));
        must(Parts.HEARD.await(10, TimeUnit.SECONDS), "not heard");
        return "ok";
    }

    private String provider() {
        Uri uri = Uri.parse("content://org.example.checks.shelf/books");
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            must(c != null && c.moveToFirst() && c.getString(0).equals("books"), "no answer");
        }
        ContentValues v = new ContentValues();
        v.put("name", "x");
        must(getContentResolver().insert(uri, v).getLastPathSegment().equals("x"), "not put in");
        return "ok";
    }

    /** The app makes accounts of its own kind, and uses them as another app would. */
    private String accounts() throws Exception {
        android.accounts.AccountManager manager = android.accounts.AccountManager.get(this);
        String kind = "org.example.checks";
        boolean known = false;
        for (android.accounts.AuthenticatorDescription one : manager.getAuthenticatorTypes()) known |= one.type.equals(kind);
        must(known, "nobody makes the accounts");
        for (android.accounts.Account old : manager.getAccountsByType(kind)) must(manager.removeAccountExplicitly(old), "not removed");
        android.accounts.Account account = new android.accounts.Account("דנה@example.org", kind);
        Bundle data = new Bundle();
        data.putString("city", "חיפה");
        CountDownLatch changed = new CountDownLatch(2);
        android.accounts.OnAccountsUpdateListener listener = all -> changed.countDown();
        onScreen(() -> {
            manager.addOnAccountsUpdatedListener(listener, null, true);
            return null;
        });
        must(manager.addAccountExplicitly(account, "secret", data), "not added");
        must(!manager.addAccountExplicitly(account, "secret", data), "added twice");
        java.io.File shared = new java.io.File("/data/system/accounts/accounts.json");
        must(new java.io.File("/data/system/boxes/" + getPackageName() + "/accounts.json").length() > 20, "it is not in the app's own folder");
        must(!shared.exists() || !new String(java.nio.file.Files.readAllBytes(shared.toPath()), "UTF-8").contains(kind), "every app can read it");
        must("secret".equals(manager.getPassword(account)), "another password");
        must("חיפה".equals(manager.getUserData(account, "city")), "other data");
        must(Arrays.asList(manager.getAccounts()).contains(account), "not in the list");
        must(changed.await(5, TimeUnit.SECONDS), "nobody is told");
        manager.removeOnAccountsUpdatedListener(listener);
        String token = manager.getAuthToken(account, "read", null, false, null, null).getResult(10, TimeUnit.SECONDS)
                .getString(android.accounts.AccountManager.KEY_AUTHTOKEN);
        must("read of דנה@example.org".equals(token), "token: " + token);
        must(token.equals(manager.peekAuthToken(account, "read")), "it is not kept");
        manager.invalidateAuthToken(kind, token);
        must(manager.peekAuthToken(account, "read") == null, "it is still there");
        must(manager.hasFeatures(account, new String[] {"good"}, null, null).getResult(10, TimeUnit.SECONDS), "not good");
        must(manager.getAccountsByTypeAndFeatures(kind, new String[] {"bad"}, null, null)
                .getResult(10, TimeUnit.SECONDS).length == 0, "bad");
        Bundle added = manager.addAccount(kind, null, null, null, null, null, null).getResult(10, TimeUnit.SECONDS);
        must("new".equals(added.getString(android.accounts.AccountManager.KEY_ACCOUNT_NAME)), "added: " + added);
        must(manager.getAccountsByType(kind).length == 2, "not two");
        for (android.accounts.Account one : manager.getAccountsByType(kind)) {
            must(manager.removeAccount(one, null, null, null).getResult(10, TimeUnit.SECONDS)
                    .getBoolean(android.accounts.AccountManager.KEY_BOOLEAN_RESULT), "not removed");
        }
        must(manager.getAccountsByType(kind).length == 0, "still there");
        try {
            manager.getPassword(new android.accounts.Account("x", "com.google"));
            throw new AssertionError("it reads the password of Google");
        } catch (SecurityException e) {
            return "ok";
        }
    }

    /** What apps look at before they use Google's services. */
    private String google() throws Exception {
        android.content.pm.PackageInfo services;
        try {
            services = getPackageManager().getPackageInfo("com.google.android.gms",
                    android.content.pm.PackageManager.GET_SIGNATURES);
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "not installed";
        }
        StringBuilder key = new StringBuilder();
        for (byte b : java.security.MessageDigest.getInstance("SHA-1").digest(services.signatures[0].toByteArray())) {
            key.append(String.format("%02x", b));
        }
        must(key.toString().equals("38918a453d07199354f8b19af05ec6562ced5788"), "another certificate: " + key);
        boolean known = false;
        for (android.accounts.AuthenticatorDescription one : android.accounts.AccountManager.get(this).getAuthenticatorTypes()) {
            known |= one.type.equals("com.google");
        }
        must(known, "nobody makes accounts of Google");
        // The way of every library of Google: bind, and ask for a service by its number.
        CountDownLatch there = new CountDownLatch(1);
        IBinder[] found = new IBinder[1];
        android.content.ServiceConnection link = new android.content.ServiceConnection() {
            @Override public void onServiceConnected(android.content.ComponentName name, IBinder service) {
                found[0] = service;
                there.countDown();
            }

            @Override public void onServiceDisconnected(android.content.ComponentName name) {}
        };
        must(bindService(new Intent("com.google.android.gms.auth.api.identity.service.signin.START")
                .setPackage("com.google.android.gms"), link, BIND_AUTO_CREATE), "it does not bind");
        must(there.await(20, TimeUnit.SECONDS), "nobody answers");
        String broker = found[0].getInterfaceDescriptor();
        unbindService(link);
        must("com.google.android.gms.common.internal.IGmsServiceBroker".equals(broker), "it is " + broker);
        must(!(found[0] instanceof android.os.Binder), "Google's services run inside of this app");
        return services.versionName;
    }

    private void later(String what, long seconds) {
        long when = System.currentTimeMillis() + seconds * 1000;
        AlarmManager alarms = getSystemService(AlarmManager.class);
        Intent ring = new Intent(this, Parts.Listener.class).setAction("ring").putExtra("file", what + ".txt").putExtra("screen", what.equals("clock"));
        if (what.equals("job")) {
            getSystemService(android.app.job.JobScheduler.class).schedule(new android.app.job.JobInfo.Builder(5,
                    new android.content.ComponentName(this, Parts.Later.class)).setMinimumLatency(seconds * 1000).build());
        } else if (what.equals("clock")) {
            alarms.setAlarmClock(new AlarmManager.AlarmClockInfo(when, null), PendingIntent.getBroadcast(this, 3, ring, PendingIntent.FLAG_IMMUTABLE));
        } else if (what.equals("cancelled")) {  // what another process of the app has set
            PendingIntent old = PendingIntent.getBroadcast(this, 3, ring, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_NO_CREATE);
            if (old != null) alarms.cancel(old);
            say(old != null ? "PASS it is found again" : "FAIL the alarm is not known any more", Color.BLACK);
            if (old == null) return;
        } else {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, PendingIntent.getBroadcast(this, 3, ring, PendingIntent.FLAG_IMMUTABLE));
        }
        try {
            java.nio.file.Files.writeString(new java.io.File(getFilesDir(), "set.txt").toPath(), what + " " + when);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private String alarm() throws Exception {
        AlarmManager alarms = getSystemService(AlarmManager.class);
        CountDownLatch rang = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger often = new java.util.concurrent.atomic.AtomicInteger();
        android.content.BroadcastReceiver hears = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context context, Intent intent) {
                often.incrementAndGet();
            }
        };
        registerReceiver(hears, new android.content.IntentFilter("org.example.checks.OFTEN"), RECEIVER_NOT_EXPORTED);
        PendingIntent again = PendingIntent.getBroadcast(this, 4, new Intent("org.example.checks.OFTEN").setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
        long since = SystemClock.elapsedRealtime();
        try {
            alarms.setRepeating(AlarmManager.ELAPSED_REALTIME, since, 10, again);
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, since + 400, "a", rang::countDown, null);
            must(rang.await(15, TimeUnit.SECONDS), "it did not ring");
            long after = SystemClock.elapsedRealtime() - since;
            must(after >= 4900, "it rang after " + after + " ms, and Android lets no app have one within 5 seconds");
            SystemClock.sleep(1000);
            must(often.get() <= 1, "one for every 10 ms came " + often.get() + " times, and Android waits a minute");
        } finally {
            alarms.cancel(again);
            unregisterReceiver(hears);
        }
        return "ok";
    }

    /** Work that waits until something changes does not run before, and hears what it was. */
    private String watcher() throws Exception {
        android.app.job.JobScheduler jobs = getSystemService(android.app.job.JobScheduler.class);
        android.content.ContentResolver all = getContentResolver();
        java.util.concurrent.BlockingQueue<String> runs = Parts.Watcher.sRuns;
        Uri shelf = Parts.Watcher.SHELF;
        try {
            Parts.Watcher.watch(this, 0);
            all.notifyChange(Uri.parse("content://org.example.checks.shelf/other/1"), null);
            String run = runs.poll(2, TimeUnit.SECONDS);
            must(run == null, "it ran before anything changed: " + run + ", and " + runs.size() + " times more");
            all.notifyChange(Uri.withAppendedPath(shelf, "1"), null);
            all.notifyChange(Uri.withAppendedPath(shelf, "2"), null);
            run = runs.poll(20, TimeUnit.SECONDS);
            must("[org.example.checks.shelf] [1, 2]".equals(run), "it heard " + run);
            run = runs.poll(2, TimeUnit.SECONDS);
            must(run == null, "it ran again, and nothing had changed: " + run);
            all.notifyChange(Uri.withAppendedPath(shelf, "3"), null);
            run = runs.poll(20, TimeUnit.SECONDS);
            must("[org.example.checks.shelf] [3]".equals(run), "the next time it heard " + run);
            Parts.Watcher.watch(this, 1000);
            run = runs.poll(20, TimeUnit.SECONDS);
            must("null [] late".equals(run), "at the latest time it heard " + run);
        } finally {
            jobs.cancel(6);
        }
        return "it ran 3 times";
    }

    /** Android's FileObserver hears of files that come, change their name and go. */
    private String watched() throws Exception {
        java.io.File folder = new java.io.File(getFilesDir(), "Watched");
        folder.mkdirs();
        java.util.concurrent.BlockingQueue<String> told = new java.util.concurrent.LinkedBlockingQueue<>();
        android.os.FileObserver observer = new android.os.FileObserver(folder, android.os.FileObserver.CREATE | android.os.FileObserver.CLOSE_WRITE
                | android.os.FileObserver.MOVED_TO | android.os.FileObserver.DELETE) {
            @Override public void onEvent(int event, String name) {
                told.add((event & ALL_EVENTS) + " " + name);
            }
        };
        observer.startWatching();
        java.io.File first = new java.io.File(folder, "First"), second = new java.io.File(folder, "second");
        java.nio.file.Files.write(first.toPath(), new byte[] {1, 2, 3});
        String[] wanted = {"256 First", "8 First", "128 second", "512 second"};
        String all = "";
        for (int i = 0; i < wanted.length; i++) {
            if (i == 2) must(first.renameTo(second), "not renamed");
            if (i == 3) must(second.delete(), "not deleted");
            String one = told.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            all += one + ", ";
            must(wanted[i].equals(one), "told " + all + "and not " + wanted[i]);
        }
        observer.stopWatching();
        folder.delete();
        return all + "nothing else";
    }

    private String clipboard() throws Exception {
        ClipboardManager c = getSystemService(ClipboardManager.class);
        c.setPrimaryClip(ClipData.newPlainText("x", "העתקה"));
        ClipData back = onScreen(c::getPrimaryClip);
        must(back != null && "העתקה".contentEquals(back.getItemAt(0).getText()), "got " + back);
        return "ok";
    }

    private String notification() {
        NotificationManager n = getSystemService(NotificationManager.class);
        n.createNotificationChannel(new NotificationChannel("c", "Channel", NotificationManager.IMPORTANCE_DEFAULT));
        must(n.getNotificationChannel("c") != null, "no channel");
        n.notify(1, new Notification.Builder(this, "c").setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("כותרת").setContentText("טקסט").setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, ChecksActivity.class), PendingIntent.FLAG_IMMUTABLE)).build());
        boolean allowed = n.areNotificationsEnabled();
        int now = n.getActiveNotifications().length;
        must(!allowed || now == 1, "active: " + now);
        n.cancel(1);
        return allowed ? "shown" : "the person did not allow them";
    }

    private String power() {
        PowerManager p = getSystemService(PowerManager.class);
        must(p.isInteractive(), "the screen is off");
        PowerManager.WakeLock lock = p.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "x:y");
        lock.acquire(1000);
        lock.release();
        return "ok";
    }

    /** There is no SIM card, and apps that ask get the answers that Android's documentation promises. */
    /** What an app hears at once when it wants a button in the panel that cannot be there.  (tests/phone.ps1 has the ones that can.) */
    private String buttons() throws Exception {
        android.app.StatusBarManager bar = getSystemService(android.app.StatusBarManager.class);
        android.graphics.drawable.Icon icon = android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.btn_star);
        int[] want = {android.app.StatusBarManager.TILE_ADD_REQUEST_ERROR_MISMATCHED_PACKAGE, android.app.StatusBarManager.TILE_ADD_REQUEST_ERROR_BAD_COMPONENT};
        ComponentName[] of = {new ComponentName("org.example.other", "org.example.other.Tile"), new ComponentName(this, Vault.class)};
        for (int i = 0; i < want.length; i++) {
            java.util.concurrent.CompletableFuture<Integer> said = new java.util.concurrent.CompletableFuture<>();
            bar.requestAddTileService(of[i], "nothing", icon, Runnable::run, said::complete);
            int got = said.get(5, java.util.concurrent.TimeUnit.SECONDS);
            must(got == want[i], of[i] + ": " + got);
        }
        must(checkSelfPermission("android.permission.BIND_QUICK_SETTINGS_TILE") == PackageManager.PERMISSION_DENIED, "it may use the buttons of others");
        return "none";
    }

    private String telephone() {
        android.telephony.TelephonyManager t = getSystemService(android.telephony.TelephonyManager.class);
        must("".equals(t.getNetworkCountryIso()), "country " + t.getNetworkCountryIso());
        must("".equals(t.getSimCountryIso()) && "".equals(t.getNetworkOperator()) && "".equals(t.getNetworkOperatorName())
                && "".equals(t.getSimOperator()) && "".equals(t.getSimOperatorName()), "a network");
        int[] cards = {android.telephony.SubscriptionManager.getDefaultSubscriptionId(), android.telephony.SubscriptionManager.getDefaultDataSubscriptionId(),
                android.telephony.SubscriptionManager.getDefaultSmsSubscriptionId(), android.telephony.SubscriptionManager.getDefaultVoiceSubscriptionId(),
                android.telephony.SubscriptionManager.getActiveDataSubscriptionId(), android.telephony.SubscriptionManager.getSlotIndex(1)};
        for (int card : cards) must(card == android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID, "a card: " + java.util.Arrays.toString(cards));
        return "none";
    }

    /**
     * Each place where an app keeps something: the first time it is written, and every later time all of it has to be
     * there as it was.  (upgrade.ps1 puts a new version of the engine between the two.)
     */
    private String whatItKeeps() throws Exception {
        SharedPreferences words = getSharedPreferences("keeps", MODE_PRIVATE);
        File file = new File(getFilesDir(), "תיקייה/פתק שלי.txt"), outside = new File(getExternalFilesDir(null), "photo.bin");
        File database = getDatabasePath("keeps.db"), closed = new File(getFilesDir(), "closed");
        byte[] photo = new byte[300_000];
        new java.util.Random(7).nextBytes(photo);
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        // (Any one of them says that this is not the first time.  Then none may be missing.)
        boolean[] there = {words.contains("name"), file.exists(), outside.exists(), database.exists(), closed.exists(), store.containsAlias("keeps")};
        int found = 0;
        for (boolean one : there) if (one) found++;
        if (found == 0) {
            must(words.edit().putString("name", "דנה").putInt("times", 1).commit(), "no words are kept");
            file.getParentFile().mkdirs();
            Files.write(file.toPath(), "חלב, לחם".getBytes("UTF-8"));
            Files.write(outside.toPath(), photo);
            try (SQLiteDatabase db = openOrCreateDatabase("keeps.db", MODE_PRIVATE, null)) {
                db.execSQL("CREATE TABLE note (id INTEGER PRIMARY KEY, words TEXT)");
                db.beginTransaction();
                for (int i = 1; i <= 500; i++) db.execSQL("INSERT INTO note VALUES (?, ?)", new Object[] {i, "שורה " + i});
                db.setTransactionSuccessful();
                db.endTransaction();
            }
            KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder("keeps", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, g.generateKey());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(c.getIV());
            out.write(c.doFinal("אישור כניסה".getBytes("UTF-8")));
            Files.write(closed.toPath(), out.toByteArray());
            return "written for the first time";
        }
        must(found == there.length, "only some of it is there: " + Arrays.toString(there));
        must("דנה".equals(words.getString("name", "")), "the words are " + words.getAll());
        must("חלב, לחם".equals(new String(Files.readAllBytes(file.toPath()), "UTF-8")), "the file is another one");
        must(Arrays.equals(photo, Files.readAllBytes(outside.toPath())), "the picture is another one");
        try (SQLiteDatabase db = openOrCreateDatabase("keeps.db", MODE_PRIVATE, null);
                android.database.Cursor c = db.rawQuery("SELECT count(*), max(words = 'שורה 500') FROM note", null)) {
            c.moveToFirst();
            must(c.getInt(0) == 500 && c.getInt(1) == 1, c.getInt(0) + " lines are in the database");
        }
        byte[] all = Files.readAllBytes(closed.toPath());
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, store.getKey("keeps", null), new GCMParameterSpec(128, all, 0, 12));
        must("אישור כניסה".equals(new String(c.doFinal(all, 12, all.length - 12), "UTF-8")), "another secret");
        int times = words.getInt("times", 0) + 1;
        must(words.edit().putInt("times", times).commit(), "no words are kept");
        return "all of it is there, time " + times;
    }

    // ---------------------------------------------------------------- keys
    private String secretKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        boolean before = store.containsAlias("aes");
        File kept = new File(getFilesDir(), "kept");
        if (before && kept.exists()) {
            // From an earlier run: the key must still open what it closed then.
            byte[] all = Files.readAllBytes(kept.toPath());
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, store.getKey("aes", null), new GCMParameterSpec(128, all, 0, 12));
            must(new String(c.doFinal(all, 12, all.length - 12), "UTF-8").equals("סוד"), "another secret");
        }
        KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder("aes", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build());
        SecretKey key = g.generateKey();
        must(key.getEncoded() == null, "the app can read the key");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        c.updateAAD(new byte[0]);
        byte[] closed = c.doFinal("סוד".getBytes("UTF-8")), iv = c.getIV();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(iv);
        out.write(closed);
        Files.write(kept.toPath(), out.toByteArray());
        closed[3] ^= 1;
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        try {
            c.doFinal(closed);
            throw new AssertionError("a changed text was opened");
        } catch (javax.crypto.AEADBadTagException e) {
            // as it should be
        }
        KeyGenerator m = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore");
        m.init(new KeyGenParameterSpec.Builder("mac", KeyProperties.PURPOSE_SIGN).build());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(m.generateKey());
        must(mac.doFinal(new byte[100]).length == 32, "length");
        return before ? "and the earlier key" : "new";
    }

    private String keyPair() throws Exception {
        StringBuilder done = new StringBuilder();
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        for (String kind : new String[] {"EC", "RSA"}) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(kind, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(kind, KeyProperties.PURPOSE_SIGN)
                    .setDigests("SHA-256").setSignaturePaddings("PKCS1").build());
            g.generateKeyPair();
            String name = "SHA256with" + (kind.equals("EC") ? "ECDSA" : "RSA");
            Signature s = Signature.getInstance(name);
            s.initSign((PrivateKey) store.getKey(kind, null));
            s.update("text".getBytes());
            byte[] signed = s.sign();
            s.initVerify(store.getCertificate(kind).getPublicKey());
            s.update("text".getBytes());
            must(s.verify(signed), "not its signature: " + kind);
            done.append(kind).append(' ');
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
        g.initialize(new KeyGenParameterSpec.Builder("oaep", KeyProperties.PURPOSE_DECRYPT)
                .setDigests("SHA-256", "SHA-1").setEncryptionPaddings("OAEPPadding").build());
        java.security.KeyPair pair = g.generateKeyPair();
        Cipher c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        // Both sides are told the same mask: the two providers have different ones when nothing is said.
        java.security.spec.AlgorithmParameterSpec how = new javax.crypto.spec.OAEPParameterSpec("SHA-256", "MGF1",
                java.security.spec.MGF1ParameterSpec.SHA1, javax.crypto.spec.PSource.PSpecified.DEFAULT);
        c.init(Cipher.ENCRYPT_MODE, pair.getPublic(), how);
        byte[] closed = c.doFinal(new byte[] {1, 2, 3});
        c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        c.init(Cipher.DECRYPT_MODE, pair.getPrivate(), how);
        must(Arrays.equals(c.doFinal(closed), new byte[] {1, 2, 3}), "oaep");
        store.deleteEntry("oaep");
        must(!store.containsAlias("oaep"), "not deleted");
        return done + "OAEP";
    }

    // ---------------------------------------------------------------- network
    /** Parts of one app that find each other by a name. */
    private void localSockets() throws Exception {
        String name = "checks \u05e9\u05dc\u05d5\u05dd";
        android.net.LocalServerSocket server = new android.net.LocalServerSocket(name);
        try {
            new android.net.LocalServerSocket(name).close();
            must(false, "a name twice");
        } catch (java.io.IOException e) {
            // (as it should)
        }
        Thread t = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                try (android.net.LocalSocket s = server.accept()) {
                    int b;
                    while ((b = s.getInputStream().read()) >= 0) s.getOutputStream().write(b + 1);
                } catch (Exception e) {
                    e.printStackTrace(System.out);
                }
            }
        });
        t.start();
        for (int i = 0; i < 3; i++) {
            try (android.net.LocalSocket s = new android.net.LocalSocket()) {
                s.connect(new android.net.LocalSocketAddress(name));
                for (int k = 0; k < 50; k++) {
                    s.getOutputStream().write(k);
                    must(s.getInputStream().read() == k + 1, "another byte at a local socket");
                }
                s.shutdownOutput();
                must(s.getInputStream().read() == -1, "a local socket does not end");
            }
        }
        t.join();
        server.close();
        try (android.net.LocalSocket s = new android.net.LocalSocket()) {
            s.connect(new android.net.LocalSocketAddress(name));
            must(false, "nobody listens any more");
        } catch (java.io.IOException e) {
            // (as it should)
        }
    }

    /** An address of IPv4, as DhcpInfo has it. */
    private static void addFour(java.util.List<Integer> to, InetAddress address) {
        if (!(address instanceof java.net.Inet4Address)) return;
        to.add(java.nio.ByteBuffer.wrap(address.getAddress()).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt());
    }

    private String localNetwork() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    int b;
                    while ((b = s.getInputStream().read()) >= 0) s.getOutputStream().write(b + 1);
                } catch (Exception e) {
                    e.printStackTrace(System.out);
                }
            });
            t.start();
            // (By its name: Android's own file says that it is 127.0.0.1, and an app asks the first address only.)
            InetAddress[] here = InetAddress.getAllByName("localhost");
            must(here.length == 1 && "127.0.0.1".equals(here[0].getHostAddress()), "localhost is " + java.util.Arrays.toString(here));
            must("localhost".equals(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}).getHostName()), "127.0.0.1 has another name");
            try (Socket s = new Socket()) {
                s.connect(new java.net.InetSocketAddress("localhost", server.getLocalPort()), 5000);
                for (int i = 0; i < 50; i++) {
                    s.getOutputStream().write(i);
                    must(s.getInputStream().read() == i + 1, "another byte");
                }
            }
            t.join();
        }
        localSockets();
        android.net.wifi.WifiManager wifi = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
        must(wifi.isWifiEnabled() && wifi.getConnectionInfo() != null && wifi.getDhcpInfo() != null, "nothing about Wi-Fi");
        android.net.ConnectivityManager networks = getSystemService(android.net.ConnectivityManager.class);
        String router = "router NOT CHECKED: there is no network";
        if (networks.getActiveNetwork() != null) {
            android.net.LinkProperties link = networks.getLinkProperties(networks.getActiveNetwork());
            must(!link.getLinkAddresses().isEmpty(), "no own address");
            must(!link.getDnsServers().isEmpty(), "no server for names");
            must(link.getRoutes().stream().anyMatch(one -> one.isDefaultRoute() && one.getGateway() != null), "no router: " + link);
            android.net.DhcpInfo given = wifi.getDhcpInfo();
            must(given.gateway != 0 && given.dns1 != 0 && given.netmask != 0, "not all about the network: " + given);
            // Both ways to ask have to say the same.  (No addresses in what is told: the log is public.)
            java.util.List<Integer> routers = new java.util.ArrayList<>(), servers = new java.util.ArrayList<>();
            for (android.net.RouteInfo one : link.getRoutes()) if (one.isDefaultRoute()) addFour(routers, one.getGateway());
            for (InetAddress one : link.getDnsServers()) addFour(servers, one);
            must(routers.contains(given.gateway), "another router, of " + routers.size());
            must(servers.contains(given.dns1), "another first server for names, of " + servers.size());
            must(given.dns2 == 0 || servers.contains(given.dns2), "another second server for names, of " + servers.size());
            router = "the same router and " + servers.size() + " servers for names";
        }
        String number = android.provider.Settings.Secure.getString(getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
        must(number != null && number.matches("[0-9a-f]{16}"), "no number of the device: " + number);
        must(number.equals(android.provider.Settings.Secure.getString(getContentResolver(), "android_id")), "another number");
        must(android.provider.Settings.Global.getString(getContentResolver(), "device_name") != null, "no name of the device");
        java.util.List<java.net.NetworkInterface> all =
                java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces());
        must(!all.isEmpty(), "no interfaces");
        // To everybody in the network, as smart devices are found.
        int heard = 0;
        try (java.net.MulticastSocket ear = new java.net.MulticastSocket(0); java.net.MulticastSocket mouth = new java.net.MulticastSocket(0)) {
            InetAddress group = InetAddress.getByName("239.77.12.5");
            ear.setSoTimeout(700);
            mouth.setTimeToLive(1);
            for (java.net.NetworkInterface way : all) {
                boolean four = false;
                for (InetAddress a : java.util.Collections.list(way.getInetAddresses())) four |= a instanceof java.net.Inet4Address;
                if (!way.isUp() || !four || way.isLoopback()) continue;
                ear.joinGroup(new java.net.InetSocketAddress(group, 0), way);
                mouth.setNetworkInterface(way);
                byte[] words = way.getName().getBytes();
                mouth.send(new java.net.DatagramPacket(words, words.length, group, ear.getLocalPort()));
                java.net.DatagramPacket got = new java.net.DatagramPacket(new byte[100], 100);
                try {
                    ear.receive(got);
                } catch (java.net.SocketTimeoutException e) {
                    throw new AssertionError("nothing heard on " + way);
                }
                must(new String(got.getData(), 0, got.getLength()).equals(way.getName()), "something else on " + way);
                heard++;
            }
        }
        return all.size() + " interfaces, " + heard + " heard, " + router;
    }

    /** What an app offers in the network, and how another one finds it: by its name, with its port, address and words. */
    private String neighbours() throws Exception {
        android.net.nsd.NsdManager all = getSystemService(android.net.nsd.NsdManager.class);
        java.util.concurrent.BlockingQueue<Object> heard = new java.util.concurrent.LinkedBlockingQueue<>();
        class Offers implements android.net.nsd.NsdManager.RegistrationListener {
            @Override public void onRegistrationFailed(android.net.nsd.NsdServiceInfo info, int error) { heard.add("not offered: " + error); }
            @Override public void onUnregistrationFailed(android.net.nsd.NsdServiceInfo info, int error) { heard.add("not taken back: " + error); }
            @Override public void onServiceRegistered(android.net.nsd.NsdServiceInfo info) { heard.add("offered " + info.getServiceName()); }
            @Override public void onServiceUnregistered(android.net.nsd.NsdServiceInfo info) { heard.add("taken back"); }
        }
        android.net.nsd.NsdManager.DiscoveryListener finds = new android.net.nsd.NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String type, int error) { heard.add("no search: " + error); }
            @Override public void onStopDiscoveryFailed(String type, int error) { heard.add("no end: " + error); }
            @Override public void onDiscoveryStarted(String type) { heard.add("search " + type); }
            @Override public void onDiscoveryStopped(String type) { heard.add("end"); }
            @Override public void onServiceFound(android.net.nsd.NsdServiceInfo info) { heard.add(info); }
            @Override public void onServiceLost(android.net.nsd.NsdServiceInfo info) { heard.add("lost " + info.getServiceName()); }
        };
        try (java.net.ServerSocket door = new java.net.ServerSocket(0)) {
            Offers[] offers = {new Offers(), new Offers()};
            for (int i = 0; i < 2; i++) {  // the second wants the same name, and gets a number
                android.net.nsd.NsdServiceInfo info = new android.net.nsd.NsdServiceInfo();
                info.setServiceName("הסלון, ח. 2");
                info.setServiceType("_checks._tcp");
                info.setPort(i == 0 ? door.getLocalPort() : 9);
                info.setAttribute("color", "כחול");
                all.registerService(info, android.net.nsd.NsdManager.PROTOCOL_DNS_SD, offers[i]);
                Object said = heard.poll(10, TimeUnit.SECONDS);
                must(("offered הסלון, ח. 2" + (i == 0 ? "" : " (2)")).equals(said), "offer " + i + ": " + said);
            }
            all.discoverServices("_checks._tcp", android.net.nsd.NsdManager.PROTOCOL_DNS_SD, finds);
            Object said = heard.poll(10, TimeUnit.SECONDS);
            must("search _checks._tcp".equals(said), "no search: " + said);
            java.util.Map<String, android.net.nsd.NsdServiceInfo> found = new java.util.TreeMap<>();
            while (found.size() < 2) {
                said = heard.poll(10, TimeUnit.SECONDS);
                must(said instanceof android.net.nsd.NsdServiceInfo, "found " + found.keySet() + ", then " + said);
                found.put(((android.net.nsd.NsdServiceInfo) said).getServiceName(), (android.net.nsd.NsdServiceInfo) said);
            }
            android.net.nsd.NsdServiceInfo one = found.get("הסלון, ח. 2");
            must(one != null && one.getServiceType().equals("_checks._tcp."), "found " + found);
            all.resolveService(one, new android.net.nsd.NsdManager.ResolveListener() {
                @Override public void onResolveFailed(android.net.nsd.NsdServiceInfo info, int error) { heard.add("not resolved: " + error); }
                @Override public void onServiceResolved(android.net.nsd.NsdServiceInfo info) { heard.add(info); }
            });
            said = heard.poll(10, TimeUnit.SECONDS);
            must(said instanceof android.net.nsd.NsdServiceInfo, "not resolved: " + said);
            one = (android.net.nsd.NsdServiceInfo) said;
            must(one.getPort() == door.getLocalPort() && one.getHost() != null, "resolved to " + one);
            must("כחול".equals(new String(one.getAttributes().get("color"), "UTF-8")), "its words are " + one.getAttributes());
            try (java.net.Socket in = new java.net.Socket()) {
                in.connect(new java.net.InetSocketAddress(one.getHost(), one.getPort()), 5000);
            }
            all.unregisterService(offers[0]);
            java.util.Set<Object> last = new java.util.TreeSet<>();
            for (int i = 0; i < 2; i++) last.add(String.valueOf(heard.poll(10, TimeUnit.SECONDS)));
            must(last.toString().equals("[lost הסלון, ח. 2, taken back]"), "at the end " + last);
            all.stopServiceDiscovery(finds);
            said = heard.poll(10, TimeUnit.SECONDS);
            must("end".equals(said), "no end: " + said);
            all.unregisterService(offers[1]);
            said = heard.poll(10, TimeUnit.SECONDS);
            must("taken back".equals(said), "not taken back: " + said);
            return "found at " + one.getHost().getClass().getSimpleName() + ", port and words are right";
        }
    }

    private String internet() throws Exception {
        ConnectivityManager c = getSystemService(ConnectivityManager.class);
        if (c.getActiveNetwork() == null) return "not connected";
        javax.net.ssl.HttpsURLConnection u = (javax.net.ssl.HttpsURLConnection)
                new java.net.URL("https://f-droid.org/robots.txt").openConnection();
        u.setConnectTimeout(10_000);
        u.setReadTimeout(10_000);
        must(u.getResponseCode() == 200, "code " + u.getResponseCode());
        return u.getCipherSuite();
    }

    // ---------------------------------------------------------------- sound
    private String sound() throws Exception {
        int rate = 48000;
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(rate / 2).build();
        must(track.getState() == AudioTrack.STATE_INITIALIZED, "not made");
        short[] wave = new short[rate / 2];
        for (int i = 0; i < wave.length; i++) wave[i] = (short) (8000 * Math.sin(i * 2 * Math.PI * 440 / rate));
        track.play();
        must(track.write(wave, 0, wave.length) == wave.length, "not written");
        SystemClock.sleep(300);
        int heard = track.getPlaybackHeadPosition();
        track.stop();
        track.release();
        must(heard > 0, "nothing was played");
        return heard + " samples, volume " + getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    /** The equalizer changes what is heard, by as much as it says. */
    private String effects() throws Exception {
        int rate = 48000;
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(rate * 2).build();
        short[] wave = new short[rate];  // 910 Hz, in the middle of the third band
        for (int i = 0; i < wave.length; i++) wave[i] = (short) (2000 * Math.sin(i * 2 * Math.PI * 910 / rate));
        must(track.write(wave, 0, wave.length) == wave.length, "not written");
        must(track.setLoopPoints(0, rate, -1) == AudioTrack.SUCCESS, "no loop");
        int session = track.getAudioSessionId();
        android.media.audiofx.Visualizer ear = new android.media.audiofx.Visualizer(session);
        android.media.audiofx.Equalizer equalizer = new android.media.audiofx.Equalizer(0, session);
        android.media.audiofx.BassBoost bass = new android.media.audiofx.BassBoost(0, session);
        android.media.audiofx.Virtualizer wide = new android.media.audiofx.Virtualizer(0, session);
        android.media.audiofx.LoudnessEnhancer loud = new android.media.audiofx.LoudnessEnhancer(session);
        android.media.audiofx.DynamicsProcessing dynamics = new android.media.audiofx.DynamicsProcessing(0, session,
                new android.media.audiofx.DynamicsProcessing.Config.Builder(0, 2, true, 3, true, 1, false, 0, true).build());
        try {
            must(ear.setCaptureSize(1024) == 0 && ear.getCaptureSize() == 1024, "the size of the wave");
            must(ear.setMeasurementMode(android.media.audiofx.Visualizer.MEASUREMENT_MODE_PEAK_RMS) == 0, "no measures");
            must(ear.setEnabled(true) == 0, "no wave");
            track.play();
            int plain = level(ear);
            must(plain > -4000 && plain < -1500, "without effects: " + plain);

            short[] range = equalizer.getBandLevelRange();
            must(equalizer.getNumberOfBands() == 5 && range[0] == -1500 && range[1] == 1500, "bands");
            short band = equalizer.getBand(910_000);
            must(band == 2 && equalizer.getCenterFreq(band) == 910_000, "the band is " + band);
            must(equalizer.getNumberOfPresets() > 0 && !equalizer.getPresetName((short) 0).isEmpty(), "no presets");
            equalizer.setBandLevel(band, (short) 1200);
            must(Math.abs(level(ear) - plain) < 50, "it works though it is off");
            must(equalizer.setEnabled(true) == 0 && equalizer.getEnabled(), "it stays off");
            int more = level(ear) - plain;
            must(Math.abs(more - 1200) < 100, "12 dB more are " + more);
            equalizer.setBandLevel(band, (short) -1200);
            must(equalizer.getBandLevel(band) == -1200, "another level: " + equalizer.getBandLevel(band));
            int less = level(ear) - plain;
            must(Math.abs(less + 1200) < 100, "12 dB less are " + less);
            try {
                equalizer.setBandLevel(band, (short) 5000);
                throw new AssertionError("a level that is none");
            } catch (IllegalArgumentException e) {
                must(equalizer.getBandLevel(band) == -1200, "it changed");
            }

            // Another one of a higher priority decides, until it is gone.
            android.media.audiofx.Equalizer other = new android.media.audiofx.Equalizer(5, session);
            must(other.hasControl() && other.getBandLevel(band) == -1200, "the other one");
            SystemClock.sleep(200);
            must(!equalizer.hasControl(), "both decide");
            try {
                equalizer.setBandLevel(band, (short) 0);
                throw new AssertionError("it may without control");
            } catch (UnsupportedOperationException e) {
                must(equalizer.getBandLevel(band) == -1200, "it changed");
            }
            other.release();
            SystemClock.sleep(200);
            must(equalizer.hasControl(), "nobody decides");
            must(equalizer.setEnabled(false) == 0, "it stays on");

            loud.setTargetGain(600);
            must(loud.setEnabled(true) == 0, "no loudness");
            int louder = level(ear) - plain;
            must(Math.abs(louder - 600) < 100, "6 dB more are " + louder);
            loud.setEnabled(false);
            bass.setStrength((short) 1000);
            wide.setStrength((short) 500);
            must(bass.setEnabled(true) == 0 && wide.setEnabled(true) == 0 && wide.getRoundedStrength() == 500, "bass and room");
            int both = level(ear) - plain;
            must(Math.abs(both) < 150, "bass and room change a tone of 910 Hz by " + both);

            bass.setEnabled(false);
            wide.setEnabled(false);
            String all = dynamics(dynamics, ear, plain);
            must(dynamics.setEnabled(false) == 0, "the dynamics stay on");

            byte[] seen = new byte[1024];
            must(ear.getWaveForm(seen) == 0, "no wave");
            int least = 255, most = 0;
            for (byte b : seen) {
                least = Math.min(least, b & 0xFF);
                most = Math.max(most, b & 0xFF);
            }
            must(least < 10 && most > 245, "the wave is from " + least + " to " + most);
            return more + " and " + less + ", " + all + ", in hundredths of dB";
        } finally {
            track.stop();
            track.release();
            for (android.media.audiofx.AudioEffect one : java.util.List.of(equalizer, bass, wide, loud, dynamics)) one.release();
            ear.release();
        }
    }

    /** Each part of the dynamics alone; the others leave the tone of 910 Hz as it is. */
    private String dynamics(android.media.audiofx.DynamicsProcessing d, android.media.audiofx.Visualizer ear, int plain) {
        for (int i = 0; i < 3; i++) {
            d.setPreEqBandAllChannelsTo(i, new android.media.audiofx.DynamicsProcessing.EqBand(true, new int[] {300, 3000, 20000}[i], 0));
        }
        // (attack, release, ratio, threshold, knee, noise gate, expander, gains before and after)
        d.setMbcBandAllChannelsTo(0, new android.media.audiofx.DynamicsProcessing.MbcBand(true, 20000, 1, 20, 1, 0, 0, -90, 1, 0, 0));
        d.setLimiterAllChannelsTo(new android.media.audiofx.DynamicsProcessing.Limiter(true, true, 0, 1, 60, 1, 0, 0));
        must(d.setEnabled(true) == 0, "no dynamics");
        int same = level(ear) - plain;
        must(Math.abs(same) < 50, "dynamics that change nothing: " + same);
        d.setInputGainAllChannelsTo(-6);
        must(d.getInputGainByChannelIndex(1) == -6, "the gain is " + d.getInputGainByChannelIndex(1));
        int gain = level(ear) - plain;
        must(Math.abs(gain + 600) < 50, "a gain of -6 dB is " + gain);
        d.setInputGainAllChannelsTo(0);
        d.setPreEqBandAllChannelsTo(1, new android.media.audiofx.DynamicsProcessing.EqBand(true, 3000, -12));
        must(d.getPreEqBandByChannelIndex(0, 1).getGain() == -12, "the band is another one");
        int band = level(ear) - plain;
        must(Math.abs(band + 1200) < 100, "a band of -12 dB is " + band);
        d.setPreEqBandAllChannelsTo(1, new android.media.audiofx.DynamicsProcessing.EqBand(true, 3000, 0));
        d.setMbcBandAllChannelsTo(0, new android.media.audiofx.DynamicsProcessing.MbcBand(true, 20000, 1, 20, 2, -40, 0, -90, 1, 0, 0));
        int half = level(ear) - plain, wanted = -(plain + 4000) / 2;
        must(Math.abs(half - wanted) < 100, "a compressor 1:2 changes by " + half + ", not " + wanted);
        d.setMbcBandAllChannelsTo(0, new android.media.audiofx.DynamicsProcessing.MbcBand(true, 20000, 1, 20, 1, 0, 0, -90, 1, 0, 0));
        d.setLimiterAllChannelsTo(new android.media.audiofx.DynamicsProcessing.Limiter(true, true, 0, 1, 60, 10, -35, 0));
        int limited = level(ear) - plain, held = -(plain + 301 + 3500) * 9 / 10;
        must(Math.abs(limited - held) < 150, "a limiter changes by " + limited + ", not " + held);
        return gain + ", " + band + ", " + half + ", " + limited;
    }

    private int level(android.media.audiofx.Visualizer ear) {
        SystemClock.sleep(300);
        android.media.audiofx.Visualizer.MeasurementPeakRms now = new android.media.audiofx.Visualizer.MeasurementPeakRms();
        must(ear.getMeasurementPeakRms(now) == 0, "it cannot be measured");
        return now.mRms;
    }

    private String tone() {
        ToneGenerator t = new ToneGenerator(AudioManager.STREAM_MUSIC, 40);
        must(t.startTone(ToneGenerator.TONE_PROP_BEEP, 100), "no tone");
        SystemClock.sleep(150);
        t.release();
        return "ok";
    }

    /** The tests put a tone of 1000 Hz where the microphone is. */
    private String microphone() {
        must(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                "it is not allowed");
        int rate = 16000;
        int least = android.media.AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        must(least > 0, "no size: " + least);
        android.media.AudioRecord record = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC,
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, least * 2);
        must(record.getState() == android.media.AudioRecord.STATE_INITIALIZED, "not made");
        short[] heard = new short[rate / 2];
        record.startRecording();
        must(record.getRecordingState() == android.media.AudioRecord.RECORDSTATE_RECORDING, "it does not start");
        long start = System.nanoTime();
        int n = 0;
        while (n < heard.length) {
            int got = record.read(heard, n, heard.length - n);
            must(got > 0, "reading gives " + got);
            n += got;
        }
        long took = (System.nanoTime() - start) / 1000000;
        record.stop();
        record.release();
        int turns = 0, loud = 0;
        for (int i = 1; i < n; i++) {
            if (heard[i - 1] < 0 && heard[i] >= 0) turns++;
            loud = Math.max(loud, Math.abs(heard[i]));
        }
        must(took > 350 && took < 1500, "half a second took " + took + " ms");
        must(loud == 0 || turns > 400 && turns < 600, turns + " turns, " + loud + " loud");
        return (loud == 0 ? "silence" : turns * 2 + " Hz, " + loud + " loud") + ", " + took + " ms, at least " + least;
    }

    /** As chat apps record and play one. */
    private String voice() throws Exception {
        File file = new File(getCacheDir(), "voice.m4a");
        android.media.MediaRecorder recorder = new android.media.MediaRecorder(this);
        recorder.setAudioSource(android.media.MediaRecorder.AudioSource.MIC);
        recorder.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4);
        recorder.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC);
        recorder.setAudioSamplingRate(16000);
        recorder.setAudioChannels(1);
        recorder.setAudioEncodingBitRate(32000);
        recorder.setOutputFile(file.getPath());
        recorder.prepare();
        recorder.start();
        SystemClock.sleep(1200);
        int loud = recorder.getMaxAmplitude();
        recorder.stop();
        recorder.release();
        must(file.length() > 500, "a file of " + file.length());
        android.media.MediaPlayer player = new android.media.MediaPlayer();
        try {
            player.setDataSource(file.getPath());
            return file.length() + " bytes, " + loud + " loud, played " + play(player);
        } finally {
            player.release();
        }
    }

    private String codecs() {
        int n = new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos().length;
        must(n > 0, "none");
        return n + " codecs";
    }

    /** A sound file of 0.6 seconds, as others make them. */
    private File wave(int high) throws Exception {
        int rate = 44100, n = rate * 6 / 10;
        ByteBuffer b = ByteBuffer.allocate(44 + 2 * n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + 2 * n).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1)
                .putShort((short) 1).putInt(rate).putInt(2 * rate).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(2 * n);
        for (int i = 0; i < n; i++) b.putShort((short) (8000 * Math.sin(i * 2 * Math.PI * high / rate)));
        File file = new File(getCacheDir(), "wave.wav");
        Files.write(file.toPath(), b.array());
        return file;
    }

    private static String play(android.media.MediaPlayer player) throws Exception {
        java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
        String[] wrong = new String[1];
        player.setOnCompletionListener(p -> ended.countDown());
        player.setOnErrorListener((p, what, extra) -> {
            wrong[0] = "error " + what + " " + extra;
            ended.countDown();
            return true;
        });
        player.prepare();
        int length = player.getDuration();
        player.start();
        must(ended.await(15, java.util.concurrent.TimeUnit.SECONDS), "it does not end, at " + player.getCurrentPosition());
        must(wrong[0] == null, wrong[0]);
        return length + " ms";
    }

    private String player() throws Exception {
        android.media.MediaPlayer player = new android.media.MediaPlayer();
        try {
            player.setDataSource(wave(330).getPath());
            return play(player);
        } finally {
            player.release();
        }
    }

    /**
     * All that an app asks of a player while it plays.  Each of these waited for ever when the player's
     * answer came in the middle of the call.
     */
    private String playerCalls() throws Exception {
        java.util.concurrent.FutureTask<String> all = new java.util.concurrent.FutureTask<>(() -> {
            android.media.MediaPlayer player = new android.media.MediaPlayer();
            java.util.concurrent.CountDownLatch found = new java.util.concurrent.CountDownLatch(1);
            player.setOnSeekCompleteListener(p -> found.countDown());
            player.setDataSource(wave(330).getPath());
            player.setLooping(true);
            player.prepare();
            for (int i = 0; i < 5; i++) {
                player.start();
                SystemClock.sleep(60);
                player.pause();
                must(!player.isPlaying(), "it plays after pause()");
            }
            player.seekTo(200);
            must(found.await(5, TimeUnit.SECONDS), "it does not find the place");
            int at = player.getCurrentPosition();
            must(at >= 100 && at <= 300, "it is at " + at + " and not at 200");
            player.setVolume(0.5f, 0.5f);
            player.start();
            must(player.isPlaying(), "it does not play again");
            player.stop();
            player.prepare();
            player.start();
            player.reset();
            player.release();
            return "at " + at + " ms";
        });
        new Thread(all, "player calls").start();
        return all.get(30, TimeUnit.SECONDS);
    }

    /** Runs a codec to its end: what goes in comes from "in", what comes out goes to "out". */
    private interface Source { int next(ByteBuffer to, long[] time) throws Exception; }
    private interface Sink { void take(ByteBuffer data, MediaCodec.BufferInfo info, MediaFormat format) throws Exception; }

    private static void run(MediaCodec codec, Source in, Sink out) throws Exception {
        codec.start();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean all = false;
        long end = SystemClock.uptimeMillis() + 30000;
        while (SystemClock.uptimeMillis() < end) {
            int at = all ? -1 : codec.dequeueInputBuffer(5000);
            if (at >= 0) {
                long[] time = new long[1];
                int size = in.next(codec.getInputBuffer(at), time);
                all = size < 0;
                codec.queueInputBuffer(at, 0, Math.max(size, 0), time[0], all ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
            }
            int got = codec.dequeueOutputBuffer(info, 5000);
            if (got < 0) continue;
            if (info.size > 0) out.take(codec.getOutputBuffer(got), info, codec.getOutputFormat());
            codec.releaseOutputBuffer(got, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
        }
        throw new AssertionError("the codec does not end");
    }

    /** Makes a film with AAC sound or AVC pictures in it, as a camera does, and reads it again. */
    private String film(boolean video) throws Exception {
        File file = new File(getCacheDir(), video ? "film.mp4" : "sound.m4a");
        MediaFormat f = video ? MediaFormat.createVideoFormat("video/avc", 320, 240) : MediaFormat.createAudioFormat("audio/mp4a-latm", 44100, 1);
        f.setInteger(MediaFormat.KEY_BIT_RATE, video ? 500000 : 96000);
        if (video) {
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, 25);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        }
        MediaCodec coder = MediaCodec.createEncoderByType(f.getString(MediaFormat.KEY_MIME));
        coder.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        android.media.MediaMuxer box = new android.media.MediaMuxer(file.getPath(), android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        int[] track = {-1}, done = {0};
        run(coder, (to, time) -> {
            if (video) {
                time[0] = done[0] * 40000L;
                if (done[0]++ >= 25) return -1;
                for (int i = 0; i < 320 * 240; i++) to.put((byte) (i % 320 < 160 ? 60 : 180));
                for (int i = 0; i < 320 * 120; i++) to.put((byte) 128);
                return 320 * 360;
            }
            time[0] = done[0] * 1000000L / 44100;
            if (done[0] >= 44100) return -1;
            int n = Math.min(1024, to.remaining() / 2);
            to.order(java.nio.ByteOrder.nativeOrder());
            for (int i = 0; i < n; i++) to.putShort((short) (8000 * Math.sin((done[0] + i) * 2 * Math.PI * 550 / 44100)));
            done[0] += n;
            return 2 * n;
        }, (data, info, format) -> {
            if (track[0] < 0) {
                track[0] = box.addTrack(format);
                box.start();
            }
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) box.writeSampleData(track[0], data, info);
        });
        String name = coder.getName();
        coder.release();
        box.stop();
        box.release();
        android.media.MediaExtractor from = new android.media.MediaExtractor();
        from.setDataSource(file.getPath());
        must(from.getTrackCount() == 1, from.getTrackCount() + " tracks");
        MediaFormat inside = from.getTrackFormat(0);
        from.selectTrack(0);
        MediaCodec reader = MediaCodec.createDecoderByType(inside.getString(MediaFormat.KEY_MIME));
        reader.configure(inside, null, null, 0);
        int[] seen = new int[3];
        run(reader, (to, time) -> {
            int size = from.readSampleData(to, 0);
            time[0] = Math.max(0, from.getSampleTime());
            from.advance();
            return size;
        }, (data, info, format) -> {
            seen[0]++;
            if (video) {
                int row = format.containsKey(MediaFormat.KEY_STRIDE) ? format.getInteger(MediaFormat.KEY_STRIDE) : 320;
                int left = data.get(info.offset + 100 * row + 40) & 255, right = data.get(info.offset + 100 * row + 280) & 255;
                if (Math.abs(left - 60) < 12 && Math.abs(right - 180) < 12) seen[1]++;
            } else {
                java.nio.ShortBuffer s = data.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer();
                for (int before = 0; s.hasRemaining(); ) {
                    int now = s.get();
                    if (before < 0 && now >= 0) seen[1]++;
                    before = now;
                }
            }
        });
        String second = reader.getName();
        reader.release();
        from.release();
        if (video) must(seen[0] == 25 && seen[1] == 25, seen[0] + " pictures, " + seen[1] + " right");
        else must(Math.abs(seen[1] - 550) < 60, seen[1] + " waves");
        return name + ", " + file.length() + " bytes, " + second;
    }

    /** A film in a window, as in a video app. */
    private String cinema() throws Exception {
        android.view.TextureView[] view = new android.view.TextureView[1];
        SurfaceTexture[] made = new SurfaceTexture[1];
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        runOnUiThread(() -> {
            view[0] = new TextureView(this);
            view[0].setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
                    made[0] = s;
                    ready.countDown();
                }
                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
                @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
            });
            addContentView(view[0], new ViewGroup.LayoutParams(320, 240));
        });
        must(ready.await(10, java.util.concurrent.TimeUnit.SECONDS), "no surface");
        android.media.MediaPlayer player = new android.media.MediaPlayer();
        try {
            player.setSurface(new Surface(made[0]));
            player.setDataSource(new File(getCacheDir(), "film.mp4").getPath());
            String length = play(player);
            Bitmap[] seen = new Bitmap[1];
            int[] copied = new int[1];
            java.util.concurrent.CountDownLatch taken = new java.util.concurrent.CountDownLatch(1);
            runOnUiThread(() -> {
                seen[0] = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888);
                // (What the person sees.  TextureView.getBitmap also has the empty edge of the decoder's memory.)
                int[] at = new int[2];
                view[0].getLocationInWindow(at);
                android.view.PixelCopy.request(getWindow(), new android.graphics.Rect(at[0], at[1], at[0] + view[0].getWidth(),
                        at[1] + view[0].getHeight()), seen[0], how -> {
                    copied[0] = how;
                    taken.countDown();
                }, new android.os.Handler(android.os.Looper.getMainLooper()));
            });
            must(taken.await(10, java.util.concurrent.TimeUnit.SECONDS), "the screen is not copied");
            must(copied[0] == android.view.PixelCopy.SUCCESS, "copy of the screen: " + copied[0]);
            int left = Color.red(seen[0].getPixel(40, 100)), right = Color.red(seen[0].getPixel(280, 100));
            if (right - left <= 90) {  // what there is instead
                StringBuilder all = new StringBuilder("the picture is");
                for (int y = 10; y < 240; y += 40) {
                    all.append(" |");
                    for (int x = 10; x < 320; x += 20) all.append(' ').append(Integer.toHexString(seen[0].getPixel(x, y)));
                }
                throw new AssertionError(all.toString());
            }
            return length + ", " + player.getVideoWidth() + "x" + player.getVideoHeight() + ", " + left + " and " + right;
        } finally {
            player.release();
            runOnUiThread(() -> ((ViewGroup) view[0].getParent()).removeView(view[0]));
        }
    }

    /** Pictures that are smaller than the surface they are for fill it, as those of a camera or a film do. */
    private String surfaceSize() throws Exception {
        android.view.SurfaceView[] view = new android.view.SurfaceView[1];
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        runOnUiThread(() -> {
            view[0] = new android.view.SurfaceView(this);
            view[0].setZOrderOnTop(true);
            view[0].getHolder().setFixedSize(640, 480);
            view[0].getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
                @Override public void surfaceCreated(android.view.SurfaceHolder holder) {}
                @Override public void surfaceDestroyed(android.view.SurfaceHolder holder) {}
                @Override public void surfaceChanged(android.view.SurfaceHolder holder, int format, int w, int h) {
                    if (w == 640 && h == 480) ready.countDown();
                }
            });
            addContentView(view[0], new ViewGroup.LayoutParams(320, 240));
        });
        try {
            must(ready.await(10, java.util.concurrent.TimeUnit.SECONDS), "no surface");
            Bitmap seen = null;
            try (android.media.ImageWriter writer = new android.media.ImageWriter.Builder(view[0].getHolder().getSurface())
                    .setWidthAndHeight(160, 120).setImageFormat(android.graphics.PixelFormat.RGBA_8888).build()) {
                for (int i = 0; i < 20 && (seen == null || !"rgbw".equals(corners(seen))); i++) {
                    android.media.Image image = writer.dequeueInputImage();
                    android.media.Image.Plane plane = image.getPlanes()[0];
                    for (int y = 0; y < 120; y++) {
                        for (int x = 0; x < 160; x++) {
                            int c = y < 60 ? x < 80 ? Color.RED : Color.GREEN : x < 80 ? Color.BLUE : Color.WHITE;
                            plane.getBuffer().putInt(y * plane.getRowStride() + x * 4, Color.alpha(c) << 24 | Color.blue(c) << 16
                                    | Color.green(c) << 8 | Color.red(c));
                        }
                    }
                    writer.queueInputImage(image);
                    SystemClock.sleep(100);
                    seen = screen(view[0]);
                }
            }
            must("rgbw".equals(corners(seen)), "on the screen it is " + corners(seen));
            return "160x120 in 640x480 in 320x240";
        } finally {
            runOnUiThread(() -> ((ViewGroup) view[0].getParent()).removeView(view[0]));
        }
    }

    /** A screen that wants to be wide is never anything else, and after it the window is as it was, without a new start. */
    private String wide() throws Exception {
        android.graphics.Rect before = getWindowManager().getCurrentWindowMetrics().getBounds();
        WideActivity.sSeen.clear();
        WideActivity.sShown = new java.util.concurrent.CompletableFuture<>();
        runOnUiThread(() -> startActivity(new Intent(this, WideActivity.class)));
        WideActivity wide = get(WideActivity.sShown, "the wide screen");
        SystemClock.sleep(1000);
        String seen = String.join(", ", WideActivity.sSeen);
        must(seen.contains("surface wide") && !seen.contains("high"), "it saw " + seen);
        must(seen.split("made").length == 2, "made more than once: " + seen);
        runOnUiThread(wide::finish);
        android.graphics.Rect after = null;
        for (int i = 0; i < 40 && !(before.equals(after) && hasWindowFocus()); i++) {
            SystemClock.sleep(100);
            after = getWindowManager().getCurrentWindowMetrics().getBounds();
        }
        must(before.equals(after) && !isDestroyed(), "after it the window is " + after + " and not " + before + (isDestroyed() ? ", and made anew" : ""));
        return seen;
    }

    /** A dialog of this screen that comes when another screen is already over it: seen only when that one is gone. */
    private String coveredDialog() throws Exception {
        CoverActivity.sShown = new java.util.concurrent.CompletableFuture<>();
        runOnUiThread(() -> startActivity(new Intent(this, CoverActivity.class)));
        CoverActivity cover = get(CoverActivity.sShown, "the other screen");
        android.app.Dialog[] dialog = new android.app.Dialog[1];
        android.view.View[] red = new android.view.View[1];
        runOnUiThread(() -> {
            red[0] = new android.view.View(this);
            red[0].setBackgroundColor(Color.RED);
            dialog[0] = new android.app.Dialog(this);
            dialog[0].requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            dialog[0].setContentView(red[0], new ViewGroup.LayoutParams(300, 500));
            dialog[0].show();
        });
        try {
            SystemClock.sleep(1500);
            must("gggg".equals(corners(screen(cover.mView))), "over the other screen there is " + corners(screen(cover.mView)));
            runOnUiThread(cover::finish);
            String seen = "";
            for (int i = 0; i < 40 && !"rrrr".equals(seen); i++) {
                SystemClock.sleep(100);
                seen = corners(screen(red[0]));
            }
            must("rrrr".equals(seen), "after the other screen is gone there is " + seen);
            return "ok";
        } finally {
            runOnUiThread(() -> {
                cover.finish();
                dialog[0].dismiss();
            });
        }
    }

    /** What the person sees where this view is.  (PixelCopy copies one surface; this is the picture made of all of them.) */
    private Bitmap screen(android.view.View view) throws Exception {
        int[] at = new int[2];
        if (!"engine".equals(android.os.Build.BRAND)) {  // Google's emulator (reference.sh): this window alone
            view.getLocationInWindow(at);
            Bitmap copy = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
            java.util.concurrent.CompletableFuture<Integer> copied = new java.util.concurrent.CompletableFuture<>();
            android.view.PixelCopy.request(getWindow(), new android.graphics.Rect(at[0], at[1], at[0] + view.getWidth(),
                    at[1] + view.getHeight()), copy, copied::complete, new android.os.Handler(getMainLooper()));
            must(get(copied, "the screen") == android.view.PixelCopy.SUCCESS, "copy of the screen: " + copied.get());
            return copy;
        }
        java.lang.reflect.Field whole = Class.forName("engine.Windows").getDeclaredField("sPicture");
        whole.setAccessible(true);
        view.getLocationOnScreen(at);
        return Bitmap.createBitmap((Bitmap) whole.get(null), at[0], at[1], view.getWidth(), view.getHeight());
    }

    // ---------------------------------------------------------------- camera
    /** Red, green, blue or white: the corners of what the camera of the test sees (show.ps1). */
    private static char colour(int c) {
        boolean r = Color.red(c) > 150, g = Color.green(c) > 150, b = Color.blue(c) > 150;
        return r && g && b ? 'w' : r && !g && !b ? 'r' : g && !r && !b ? 'g' : b && !r && !g ? 'b' : '?';
    }

    private static String corners(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        return "" + colour(b.getPixel(w / 4, h / 4)) + colour(b.getPixel(w * 3 / 4, h / 4))
                + colour(b.getPixel(w / 4, h * 3 / 4)) + colour(b.getPixel(w * 3 / 4, h * 3 / 4));
    }

    private static int yuv(android.media.Image.Plane[] p, int x, int y) {
        int l = p[0].getBuffer().get(y * p[0].getRowStride() + x * p[0].getPixelStride()) & 0xFF;
        int u = (p[1].getBuffer().get(y / 2 * p[1].getRowStride() + x / 2 * p[1].getPixelStride()) & 0xFF) - 128;
        int v = (p[2].getBuffer().get(y / 2 * p[2].getRowStride() + x / 2 * p[2].getPixelStride()) & 0xFF) - 128;
        return Color.rgb(Math.max(0, Math.min(255, (int) (l + 1.402 * v))),
                Math.max(0, Math.min(255, (int) (l - 0.344 * u - 0.714 * v))), Math.max(0, Math.min(255, (int) (l + 1.772 * u))));
    }

    private static <T> T get(java.util.concurrent.CompletableFuture<T> what, String name) throws Exception {
        try {
            return what.get(10, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new AssertionError("nothing came: " + name);
        }
    }

    /** One open camera, with the surfaces that it fills. */
    private final class Filming implements AutoCloseable {
        final android.hardware.camera2.CameraManager manager = getSystemService(android.hardware.camera2.CameraManager.class);
        final android.os.HandlerThread thread = new android.os.HandlerThread("camera of the test");
        final java.util.concurrent.CompletableFuture<Void> closed = new java.util.concurrent.CompletableFuture<>();
        final android.os.Handler handler;
        android.hardware.camera2.CameraCharacteristics facts;
        android.hardware.camera2.CameraDevice device;
        android.hardware.camera2.CameraCaptureSession session;

        Filming(boolean front) throws Exception {
            thread.start();
            handler = new android.os.Handler(thread.getLooper());
            String id = null;
            for (String one : manager.getCameraIdList()) {
                android.hardware.camera2.CameraCharacteristics c = manager.getCameraCharacteristics(one);
                if (c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == (front ? 0 : 1)) {
                    id = one;
                    facts = c;
                }
            }
            must(id != null, "no such camera among " + Arrays.toString(manager.getCameraIdList()));
            java.util.concurrent.CompletableFuture<android.hardware.camera2.CameraDevice> open = new java.util.concurrent.CompletableFuture<>();
            manager.openCamera(id, new android.hardware.camera2.CameraDevice.StateCallback() {
                @Override public void onOpened(android.hardware.camera2.CameraDevice c) {
                    open.complete(c);
                }
                @Override public void onDisconnected(android.hardware.camera2.CameraDevice c) {
                    open.completeExceptionally(new Exception("disconnected"));
                }
                @Override public void onError(android.hardware.camera2.CameraDevice c, int error) {
                    System.out.println("the camera says error " + error);
                    open.completeExceptionally(new Exception("error " + error));
                }
                @Override public void onClosed(android.hardware.camera2.CameraDevice c) {
                    closed.complete(null);
                }
            }, handler);
            device = get(open, "the camera");
        }

        void begin(Surface... surfaces) throws Exception {
            java.util.concurrent.CompletableFuture<android.hardware.camera2.CameraCaptureSession> ready = new java.util.concurrent.CompletableFuture<>();
            device.createCaptureSession(Arrays.asList(surfaces), new android.hardware.camera2.CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(android.hardware.camera2.CameraCaptureSession s) {
                    ready.complete(s);
                }
                @Override public void onConfigureFailed(android.hardware.camera2.CameraCaptureSession s) {
                    ready.completeExceptionally(new Exception("the surfaces are refused"));
                }
            }, handler);
            session = get(ready, "the session");
        }

        @Override public void close() throws Exception {
            if (device != null) {
                device.close();
                get(closed, "the end of the camera");
            }
            thread.quitSafely();
        }
    }

    /** Shows the camera, reads its dots and takes a photo. */
    private String camera(boolean front) throws Exception {
        android.util.Size size = new android.util.Size(640, 480);
        android.view.TextureView[] view = new android.view.TextureView[1];
        java.util.concurrent.CompletableFuture<SurfaceTexture> made = new java.util.concurrent.CompletableFuture<>();
        runOnUiThread(() -> {
            view[0] = new TextureView(this);
            view[0].setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
                    made.complete(s);
                }
                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
                @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
            });
            addContentView(view[0], new ViewGroup.LayoutParams(320, 240));
        });
        SurfaceTexture texture = get(made, "the surface");
        texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
        Surface preview = new Surface(texture);
        android.media.ImageReader photos = android.media.ImageReader.newInstance(640, 480, android.graphics.ImageFormat.JPEG, 2);
        android.media.ImageReader dots = android.media.ImageReader.newInstance(640, 480, android.graphics.ImageFormat.YUV_420_888, 2);
        try (Filming camera = new Filming(front)) {
            android.hardware.camera2.params.StreamConfigurationMap map =
                    camera.facts.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            must(Arrays.asList(map.getOutputSizes(SurfaceTexture.class)).contains(size)
                    && Arrays.asList(map.getOutputSizes(android.graphics.ImageFormat.JPEG)).contains(size)
                    && Arrays.asList(map.getOutputSizes(android.graphics.ImageFormat.YUV_420_888)).contains(size), "sizes: " + map);
            must(getPackageManager().hasSystemFeature("android.hardware.camera.any"), "the phone says that it has no camera");
            camera.begin(preview, photos.getSurface(), dots.getSurface());

            AtomicReference<String> read = new AtomicReference<>();
            java.util.concurrent.atomic.AtomicInteger pictures = new java.util.concurrent.atomic.AtomicInteger();
            dots.setOnImageAvailableListener(reader -> {
                try (android.media.Image image = reader.acquireLatestImage()) {
                    if (image == null) return;
                    android.media.Image.Plane[] p = image.getPlanes();
                    read.set("" + colour(yuv(p, 160, 120)) + colour(yuv(p, 480, 120)) + colour(yuv(p, 160, 360)) + colour(yuv(p, 480, 360)));
                    pictures.incrementAndGet();
                }
            }, camera.handler);
            java.util.concurrent.CountDownLatch results = new java.util.concurrent.CountDownLatch(20);
            AtomicReference<String> wrong = new AtomicReference<>();
            long[] last = {0, -1};
            android.hardware.camera2.CaptureRequest.Builder show =
                    camera.device.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW);
            show.addTarget(preview);
            show.addTarget(dots.getSurface());
            camera.session.setRepeatingRequest(show.build(), new android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(android.hardware.camera2.CameraCaptureSession s,
                        android.hardware.camera2.CaptureRequest r, android.hardware.camera2.TotalCaptureResult result) {
                    long time = result.get(android.hardware.camera2.CaptureResult.SENSOR_TIMESTAMP);
                    if (time <= last[0]) wrong.set("the time goes back");
                    if (result.getFrameNumber() != last[1] + 1) wrong.set("picture " + result.getFrameNumber() + " after " + last[1]);
                    last[0] = time;
                    last[1] = result.getFrameNumber();
                    results.countDown();
                }
                @Override public void onCaptureFailed(android.hardware.camera2.CameraCaptureSession s,
                        android.hardware.camera2.CaptureRequest r, android.hardware.camera2.CaptureFailure f) {
                    wrong.set("a picture failed: " + f.getReason());
                }
            }, camera.handler);
            long begin = SystemClock.uptimeMillis();
            must(results.await(10, TimeUnit.SECONDS), "only " + (20 - results.getCount()) + " results");
            long took = SystemClock.uptimeMillis() - begin;
            must(wrong.get() == null, wrong.get());
            must("rgbw".equals(read.get()) && pictures.get() >= 5, "the dots are " + read.get() + " in " + pictures + " pictures");

            java.util.concurrent.CompletableFuture<byte[]> photo = new java.util.concurrent.CompletableFuture<>();
            photos.setOnImageAvailableListener(reader -> {
                try (android.media.Image image = reader.acquireNextImage()) {
                    byte[] data = new byte[image.getPlanes()[0].getBuffer().remaining()];
                    image.getPlanes()[0].getBuffer().get(data);
                    photo.complete(data);
                }
            }, camera.handler);
            android.hardware.camera2.CaptureRequest.Builder take =
                    camera.device.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_STILL_CAPTURE);
            take.addTarget(photos.getSurface());
            take.set(android.hardware.camera2.CaptureRequest.JPEG_ORIENTATION, 90);
            camera.session.capture(take.build(), null, camera.handler);
            byte[] file = get(photo, "the photo");
            Bitmap picture = android.graphics.BitmapFactory.decodeByteArray(file, 0, file.length);
            must(picture != null && picture.getWidth() == 640 && picture.getHeight() == 480, "no photo in " + file.length + " bytes");
            must("rgbw".equals(corners(picture)), "the photo is " + corners(picture));
            android.media.ExifInterface exif = new android.media.ExifInterface(new java.io.ByteArrayInputStream(file));
            must(exif.getAttributeInt("Orientation", 0) == 6 && exif.getAttribute("DateTimeOriginal") != null,
                    "facts: " + exif.getAttribute("Orientation") + ", " + exif.getAttribute("DateTimeOriginal"));

            Bitmap[] seen = {Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)};
            java.util.concurrent.CompletableFuture<Integer> copied = new java.util.concurrent.CompletableFuture<>();
            runOnUiThread(() -> {
                int[] at = new int[2];
                view[0].getLocationInWindow(at);
                android.view.PixelCopy.request(getWindow(), new android.graphics.Rect(at[0], at[1], at[0] + view[0].getWidth(),
                        at[1] + view[0].getHeight()), seen[0], copied::complete, new android.os.Handler(android.os.Looper.getMainLooper()));
            });
            must(get(copied, "the screen") == android.view.PixelCopy.SUCCESS, "copy of the screen: " + copied.get());
            // (People see themselves as in a mirror.)
            must((front ? "grwb" : "rgbw").equals(corners(seen[0])), "on the screen it is " + corners(seen[0]));
            camera.session.stopRepeating();
            return 20_000 / Math.max(1, took) + " pictures a second, photo of " + file.length + " bytes";
        } finally {
            preview.release();
            photos.close();
            dots.close();
            runOnUiThread(() -> ((ViewGroup) view[0].getParent()).removeView(view[0]));
        }
    }

    /** android.hardware.Camera, as scanners of codes use it. */
    @SuppressWarnings("deprecation")
    private String oldCamera() throws Exception {
        android.view.SurfaceView[] view = new android.view.SurfaceView[1];
        java.util.concurrent.CompletableFuture<android.view.SurfaceHolder> made = new java.util.concurrent.CompletableFuture<>();
        runOnUiThread(() -> {
            view[0] = new android.view.SurfaceView(this);
            view[0].getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
                @Override public void surfaceCreated(android.view.SurfaceHolder holder) {
                    made.complete(holder);
                }
                @Override public void surfaceChanged(android.view.SurfaceHolder holder, int format, int w, int h) {}
                @Override public void surfaceDestroyed(android.view.SurfaceHolder holder) {}
            });
            addContentView(view[0], new ViewGroup.LayoutParams(320, 240));
        });
        android.view.SurfaceHolder holder = get(made, "the surface");
        must(android.hardware.Camera.getNumberOfCameras() > 0, "no cameras");
        android.hardware.Camera.CameraInfo info = new android.hardware.Camera.CameraInfo();
        android.hardware.Camera.getCameraInfo(0, info);
        must(info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_BACK, "the first camera is not on the back");
        android.hardware.Camera camera = android.hardware.Camera.open();
        try {
            android.hardware.Camera.Parameters facts = camera.getParameters();
            android.hardware.Camera.Size size = facts.getPreviewSize();
            must(size.width == 640 && size.height == 480 && facts.getSupportedPreviewSizes().contains(size)
                    && facts.getSupportedPictureSizes().contains(size), "sizes: " + facts.flatten());
            facts.setPictureSize(640, 480);
            facts.setRotation(90);
            facts.setFocusMode(android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            facts.setZoom(facts.getMaxZoom());
            camera.setParameters(facts);
            facts.setZoom(0);
            camera.setParameters(facts);
            must(camera.getParameters().getZoom() == 0, "the zoom stays");
            facts.setPreviewSize(641, 480);
            try {
                camera.setParameters(facts);
                must(false, "a size that does not exist is taken");
            } catch (RuntimeException expected) {
                must(camera.getParameters().getPreviewSize().width == 640, "the size changed");
            }

            java.util.concurrent.LinkedBlockingQueue<byte[]> pictures = new java.util.concurrent.LinkedBlockingQueue<>();
            int length = 640 * 480 * 3 / 2;
            camera.setPreviewDisplay(holder);
            camera.setDisplayOrientation(0);
            for (int i = 0; i < 2; i++) camera.addCallbackBuffer(new byte[length]);
            camera.setPreviewCallbackWithBuffer((data, c) -> {
                pictures.add(data.clone());
                c.addCallbackBuffer(data);
            });
            camera.startPreview();
            long begin = SystemClock.uptimeMillis();
            byte[] one = null;
            for (int i = 0; i < 20; i++) {
                one = pictures.poll(10, TimeUnit.SECONDS);
                must(one != null, "only " + i + " pictures");
            }
            long took = SystemClock.uptimeMillis() - begin;
            StringBuilder seen = new StringBuilder();
            for (int[] at : new int[][] {{160, 120}, {480, 120}, {160, 360}, {480, 360}}) {
                int l = one[at[1] * 640 + at[0]] & 0xFF, uv = 640 * 480 + at[1] / 2 * 640 + at[0];
                int v = (one[uv] & 0xFF) - 128, u = (one[uv + 1] & 0xFF) - 128;
                seen.append(colour(Color.rgb(Math.max(0, Math.min(255, (int) (l + 1.402 * v))),
                        Math.max(0, Math.min(255, (int) (l - 0.344 * u - 0.714 * v))), Math.max(0, Math.min(255, (int) (l + 1.772 * u))))));
            }
            must("rgbw".contentEquals(seen), "the dots are " + seen);

            java.util.concurrent.CompletableFuture<Boolean> sharp = new java.util.concurrent.CompletableFuture<>();
            camera.autoFocus((good, c) -> sharp.complete(good));
            must(get(sharp, "the focus"), "it does not focus");
            for (int i = 0; i < 2; i++) {  // (the preview stops for a photo, and can be started again)
                java.util.concurrent.CompletableFuture<byte[]> photo = new java.util.concurrent.CompletableFuture<>();
                camera.takePicture(null, null, (data, c) -> photo.complete(data));
                byte[] file = get(photo, "the photo");
                Bitmap picture = android.graphics.BitmapFactory.decodeByteArray(file, 0, file.length);
                must(picture != null && picture.getWidth() == 640 && "rgbw".equals(corners(picture)), "the photo is "
                        + (picture == null ? "nothing" : corners(picture)));
                int turn = new android.media.ExifInterface(new java.io.ByteArrayInputStream(file)).getAttributeInt("Orientation", 0);
                must(turn == 6, "the photo is turned " + turn);
                camera.startPreview();
            }
            File film = new File(getCacheDir(), "old.mp4");
            android.media.MediaRecorder recorder = new android.media.MediaRecorder(this);
            try {
                camera.unlock();
                recorder.setCamera(camera);
                recorder.setVideoSource(android.media.MediaRecorder.VideoSource.CAMERA);
                recorder.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4);
                recorder.setVideoEncoder(android.media.MediaRecorder.VideoEncoder.H264);
                recorder.setVideoSize(640, 480);
                recorder.setVideoFrameRate(30);
                recorder.setVideoEncodingBitRate(2_000_000);
                recorder.setOutputFile(film.getPath());
                recorder.prepare();
                recorder.start();
                SystemClock.sleep(3000);
                recorder.stop();
            } finally {
                recorder.release();
                camera.lock();
            }
            pictures.clear();
            must(pictures.poll(10, TimeUnit.SECONDS) != null, "no pictures after the film");
            camera.stopPreview();
            return 20_000 / Math.max(1, took) + " pictures a second, film: " + look(film);
        } finally {
            camera.setPreviewCallbackWithBuffer(null);  // (some may still be on their way)
            camera.release();
            runOnUiThread(() -> ((ViewGroup) view[0].getParent()).removeView(view[0]));
        }
    }

    private String cameraFilm() throws Exception {
        for (int id = 0; id < 2; id++) {
            must(android.media.CamcorderProfile.hasProfile(id, android.media.CamcorderProfile.QUALITY_480P)
                    && android.media.CamcorderProfile.get(id, android.media.CamcorderProfile.QUALITY_HIGH).videoFrameHeight == 720,
                    "the qualities of camera " + id);
        }
        File file = new File(getCacheDir(), "camera.mp4");
        android.media.MediaRecorder recorder = new android.media.MediaRecorder(this);
        try (Filming camera = new Filming(true)) {
            recorder.setVideoSource(android.media.MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(android.media.MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(640, 480);
            recorder.setVideoFrameRate(30);
            recorder.setVideoEncodingBitRate(2_000_000);
            recorder.setOutputFile(file.getPath());
            recorder.prepare();
            Surface to = recorder.getSurface();
            camera.begin(to);
            android.hardware.camera2.CaptureRequest.Builder film =
                    camera.device.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_RECORD);
            film.addTarget(to);
            camera.session.setRepeatingRequest(film.build(), null, camera.handler);
            recorder.start();
            SystemClock.sleep(3000);
            camera.session.stopRepeating();
            recorder.stop();
        } finally {
            recorder.release();
        }
        return look(file);
    }

    /** A film of the camera. */
    private String look(File file) throws Exception {
        try (android.media.MediaMetadataRetriever facts = new android.media.MediaMetadataRetriever()) {
            facts.setDataSource(file.getPath());
            int length = Integer.parseInt(facts.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
            int count = Integer.parseInt(facts.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT));
            Bitmap one = facts.getFrameAtTime(500_000);
            must(one != null && one.getWidth() == 640 && "rgbw".equals(corners(one)), "in the film it is " + (one == null ? "nothing" : corners(one)));
            must(length > 1500 && count > 10, length + " ms, " + count + " pictures");
            return length + " ms, " + count + " pictures, " + file.length() + " bytes";
        }
    }

    // ---------------------------------------------------------------- graphics
    private static EGLDisplay sDisplay;

    /** Draws green with GL to a surface, or to one that nobody sees. */
    private String draw(Surface to) {
        return draw(to, 0);
    }

    /** (With a little blue, that nobody sees, its program is another one: nothing that was kept fits it.) */
    private String draw(Surface to, double blue) {
        sDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        must(EGL14.eglInitialize(sDisplay, v, 0, v, 1), "EGL does not start");
        EGLConfig[] configs = new EGLConfig[1];
        int[] n = new int[1];
        must(EGL14.eglChooseConfig(sDisplay, new int[] {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, 4, EGL14.EGL_SURFACE_TYPE,
                to == null ? EGL14.EGL_PBUFFER_BIT : EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE}, 0, configs, 0, 1, n, 0)
                && n[0] > 0, "no configuration");
        EGLContext context = EGL14.eglCreateContext(sDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        must(context != EGL14.EGL_NO_CONTEXT, "no context");
        EGLSurface surface = to == null ? EGL14.eglCreatePbufferSurface(sDisplay, configs[0],
                new int[] {EGL14.EGL_WIDTH, 64, EGL14.EGL_HEIGHT, 64, EGL14.EGL_NONE}, 0)
                : EGL14.eglCreateWindowSurface(sDisplay, configs[0], to, new int[] {EGL14.EGL_NONE}, 0);
        must(EGL14.eglMakeCurrent(sDisplay, surface, surface, context), "not current");
        int program = GLES20.glCreateProgram();
        String[] code = {"attribute vec2 p; void main() { gl_Position = vec4(p, 0., 1.); }",
                "precision mediump float; void main() { gl_FragColor = vec4(0., 1., "
                        + String.format(java.util.Locale.ROOT, "%.12f", blue) + ", 1.); }"};
        for (int i = 0; i < 2; i++) {
            int shader = GLES20.glCreateShader(i == 0 ? GLES20.GL_VERTEX_SHADER : GLES20.GL_FRAGMENT_SHADER);
            GLES20.glShaderSource(shader, code[i]);
            GLES20.glCompileShader(shader);
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, v, 0);
            must(v[0] == 1, "shader: " + GLES20.glGetShaderInfoLog(shader));
            GLES20.glAttachShader(program, shader);
        }
        GLES20.glLinkProgram(program);
        GLES20.glUseProgram(program);
        java.nio.FloatBuffer points = ByteBuffer.allocateDirect(24).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
        points.put(new float[] {-1, -1, 3, -1, -1, 3}).position(0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, points);
        GLES20.glClearColor(1, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        ByteBuffer pixel = ByteBuffer.allocateDirect(4);
        GLES20.glReadPixels(5, 5, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel);
        must(pixel.get(0) == 0 && pixel.get(1) == -1, "another colour " + pixel.get(0) + " " + pixel.get(1));
        String name = GLES20.glGetString(GLES20.GL_RENDERER);
        if (to == null) packed();
        if (to != null) must(EGL14.eglSwapBuffers(sDisplay, surface), "not shown");
        EGL14.eglMakeCurrent(sDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        EGL14.eglDestroySurface(sDisplay, surface);
        EGL14.eglDestroyContext(sDisplay, context);
        return name;
    }

    /**
     * One thread draws, and others end at the same time, while they still have what they drew with.  The first of its
     * programs is made in the middle of that: only then does Windows get the library that makes them, and its threads.
     */
    private String drawingThreads() throws Exception {
        sDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        must(EGL14.eglInitialize(sDisplay, v, 0, v, 1), "EGL does not start");
        EGLConfig[] configs = new EGLConfig[1];
        int[] n = new int[1];
        must(EGL14.eglChooseConfig(sDisplay, new int[] {EGL14.EGL_RENDERABLE_TYPE, 4, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE}, 0, configs, 0, 1, n, 0) && n[0] > 0, "no configuration");
        long until = SystemClock.uptimeMillis() + 10_000;
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        java.util.List<Future<?>> all = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            all.add(pool.submit(() -> {
                while (SystemClock.uptimeMillis() < until) {
                    EGLContext context = EGL14.eglCreateContext(sDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                            new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
                    EGLSurface surface = EGL14.eglCreatePbufferSurface(sDisplay, configs[0],
                            new int[] {EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE}, 0);
                    AtomicReference<String> wrong = new AtomicReference<>();
                    Thread one = new Thread(() -> {
                        if (!EGL14.eglMakeCurrent(sDisplay, surface, surface, context)) wrong.set("not current");
                        GLES20.glClearColor(0, 0, 1, 1);
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                        ByteBuffer pixel = ByteBuffer.allocateDirect(4);
                        GLES20.glReadPixels(5, 5, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel);
                        if (pixel.get(2) != -1) wrong.set("another colour " + pixel.get(2));
                    }, "ends");
                    one.start();
                    one.join(20_000);
                    must(!one.isAlive(), "a thread does not end");
                    must(wrong.get() == null, wrong.get());
                    EGL14.eglDestroySurface(sDisplay, surface);
                    EGL14.eglDestroyContext(sDisplay, context);
                    ended.incrementAndGet();
                }
                return null;
            }));
        }
        int drawn = 0;
        Thread.sleep(1000);
        for (long some = System.nanoTime() % 1_000_000; SystemClock.uptimeMillis() < until; drawn++) draw(null, (some + drawn) * 1e-10);
        for (Future<?> f : all) f.get(20, TimeUnit.SECONDS);
        pool.shutdown();
        return drawn + " drawings while " + ended + " threads ended";
    }

    /**
     * A program for drawing that is very long: who made it waits, and whoever else draws goes on.  The first drawing with it
     * is another matter: there the driver makes its own machine code, and there is one card for everybody.  (Without a real
     * card Windows' own software does all of it at that moment, and that is told and not judged so strictly.)
     */
    private String longProgram() throws Exception {
        sDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        must(EGL14.eglInitialize(sDisplay, v, 0, v, 1), "EGL does not start");
        EGLConfig[] configs = new EGLConfig[1];
        must(EGL14.eglChooseConfig(sDisplay, new int[] {EGL14.EGL_RENDERABLE_TYPE, 4, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE}, 0, configs, 0, 1, v, 0) && v[0] > 0, "no configuration");
        // (Another one each time: a program that was seen before is kept.)
        StringBuilder code = new StringBuilder("precision highp float; uniform vec4 u; void main() { vec4 c = gl_FragCoord * u + "
                + System.nanoTime() % 1000 + ".5;\n");
        for (int i = 0; i < 2500; i++) code.append("c = fract(c.yzwx * 1.").append(i + 1).append(" + sin(c * ").append(i).append(".5) * u);\n");
        code.append("gl_FragColor = vec4(c.x * 0.0, 1.0, 0.0, 1.0); }");
        java.util.concurrent.CompletableFuture<Long> made = new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.atomic.AtomicBoolean linked = new java.util.concurrent.atomic.AtomicBoolean();
        Thread maker = new Thread(() -> {
            try {
                current(configs[0]);
                long began = SystemClock.uptimeMillis();
                int program = GLES20.glCreateProgram();
                String[] both = {"attribute vec2 p; void main() { gl_Position = vec4(p, 0, 1); }", code.toString()};
                for (int i = 0; i < 2; i++) {
                    int shader = GLES20.glCreateShader(i == 0 ? GLES20.GL_VERTEX_SHADER : GLES20.GL_FRAGMENT_SHADER);
                    GLES20.glShaderSource(shader, both[i]);
                    GLES20.glCompileShader(shader);
                    GLES20.glAttachShader(program, shader);
                }
                GLES20.glBindAttribLocation(program, 0, "p");
                GLES20.glLinkProgram(program);
                int[] good = new int[1];
                GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, good, 0);
                must(good[0] == 1, "it is refused: " + GLES20.glGetProgramInfoLog(program));
                linked.set(true);
                Thread.sleep(100);  // (whoever draws just now ends it before the first drawing)
                GLES20.glUseProgram(program);
                java.nio.FloatBuffer all = ByteBuffer.allocateDirect(24).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
                all.put(new float[] {-1, -1, 3, -1, -1, 3}).position(0);
                GLES20.glEnableVertexAttribArray(0);
                GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, all);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
                must(green() == -1, "it draws another colour");
                made.complete(SystemClock.uptimeMillis() - began);
            } catch (Throwable e) {
                made.completeExceptionally(e);
            }
        }, "long program");
        current(configs[0]);
        maker.start();
        long longest = 0, first = 0, before = SystemClock.uptimeMillis();
        int drawn = 0;
        for (; !made.isDone() && drawn < 1_000_000; drawn++) {
            boolean making = !linked.get();
            GLES20.glClearColor(0, drawn % 2, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            must(green() == -(drawn % 2), "another colour");
            long now = SystemClock.uptimeMillis();
            if (making) longest = Math.max(longest, now - before);
            else first = Math.max(first, now - before);
            before = now;
        }
        long took = made.get(1, TimeUnit.SECONDS);
        maker.join();
        EGL14.eglMakeCurrent(sDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        String told = "made in " + took + " ms; " + drawn + " other drawings in that time, " + longest + " ms at most between two, and " + first + " when it was first used";
        must(took < 60_000 && longest < 1000 && first < 10_000, told);
        return told;
    }

    /** A small picture of its own for this thread to draw on. */
    private static void current(EGLConfig config) {
        EGLContext context = EGL14.eglCreateContext(sDisplay, config, EGL14.EGL_NO_CONTEXT,
                new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        EGLSurface surface = EGL14.eglCreatePbufferSurface(sDisplay, config,
                new int[] {EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE}, 0);
        must(EGL14.eglMakeCurrent(sDisplay, surface, surface, context), "not current");
    }

    private static byte green() {
        ByteBuffer pixel = ByteBuffer.allocateDirect(4);
        GLES20.glReadPixels(5, 5, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel);
        return pixel.get(1);
    }

    /** Textures as games bring them; the context of draw() is current. */
    private static void packed() {
        must(android.opengl.ETC1Util.isETC1Supported(), "no ETC1");
        int side = 16;
        ByteBuffer in = ByteBuffer.allocateDirect(side * side * 3), out = ByteBuffer.allocateDirect(android.opengl.ETC1.getEncodedDataSize(side, side));
        in.order(java.nio.ByteOrder.nativeOrder());
        out.order(java.nio.ByteOrder.nativeOrder());
        for (int i = 0; i < side * side; i++) in.put((byte) 200).put((byte) 100).put((byte) 40);
        in.position(0);
        android.opengl.ETC1.encodeImage(in, side, side, 3, side * 3, out);
        out.position(0);
        int[] texture = new int[1];
        GLES20.glGenTextures(1, texture, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glCompressedTexImage2D(GLES20.GL_TEXTURE_2D, 0, android.opengl.ETC1.ETC1_RGB8_OES, side, side, 0, out.capacity(), out);
        must(GLES20.glGetError() == 0, "an ETC1 texture is refused");
        int program = GLES20.glCreateProgram();
        String[] code = {"attribute vec2 p; varying vec2 t; void main() { t = p * .5 + .5; gl_Position = vec4(p, 0, 1); }",
                "precision mediump float; varying vec2 t; uniform sampler2D s; void main() { gl_FragColor = texture2D(s, t); }"};
        for (int i = 0; i < 2; i++) {
            int shader = GLES20.glCreateShader(i == 0 ? GLES20.GL_VERTEX_SHADER : GLES20.GL_FRAGMENT_SHADER);
            GLES20.glShaderSource(shader, code[i]);
            GLES20.glCompileShader(shader);
            GLES20.glAttachShader(program, shader);
        }
        GLES20.glBindAttribLocation(program, 0, "p");
        GLES20.glLinkProgram(program);
        GLES20.glUseProgram(program);
        java.nio.FloatBuffer corners = ByteBuffer.allocateDirect(32).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
        corners.put(new float[] {-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, corners);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        ByteBuffer seen = ByteBuffer.allocateDirect(4);
        GLES20.glReadPixels(5, 5, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, seen);
        int r = seen.get(0) & 255, g = seen.get(1) & 255, b = seen.get(2) & 255;
        must(Math.abs(r - 200) < 12 && Math.abs(g - 100) < 12 && Math.abs(b - 40) < 12, "ETC1 shows " + r + ", " + g + ", " + b);
        must(GLES20.glGetError() == 0, "a texture: an error");
        GLES20.glDisableVertexAttribArray(0);
        GLES20.glDeleteTextures(1, texture, 0);
        GLES20.glDeleteProgram(program);
    }

    private String graphics() {
        return draw(null);
    }

    /** OpenGL ES 1, as older games use it: the upper half of a picture is green, and the lower one red. */
    private String oldGraphics() throws Exception {
        android.media.ImageReader reader = android.media.ImageReader.newInstance(64, 64, android.graphics.PixelFormat.RGBA_8888, 2);
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] n = new int[2];
        must(EGL14.eglInitialize(display, n, 0, n, 1), "EGL does not start");
        EGLConfig[] configs = new EGLConfig[1];
        must(EGL14.eglChooseConfig(display, new int[] {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE,
                EGL14.EGL_OPENGL_ES_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE}, 0, configs, 0, 1, n, 0) && n[0] > 0,
                "no configuration");
        EGLContext context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, new int[] {EGL14.EGL_NONE}, 0);
        must(context != EGL14.EGL_NO_CONTEXT, "no context");
        EGLSurface surface = EGL14.eglCreateWindowSurface(display, configs[0], reader.getSurface(), new int[] {EGL14.EGL_NONE}, 0);
        must(EGL14.eglMakeCurrent(display, surface, surface, context), "not current");
        try {
            String version = GLES10.glGetString(GLES10.GL_VERSION);
            GLES10.glViewport(0, 0, 64, 64);
            GLES10.glClearColor(1, 0, 0, 1);
            GLES10.glClear(GLES10.GL_COLOR_BUFFER_BIT);
            GLES10.glMatrixMode(GLES10.GL_PROJECTION);
            GLES10.glLoadIdentity();
            GLES10.glOrthof(0, 64, 0, 64, -1, 1);
            GLES10.glMatrixMode(GLES10.GL_MODELVIEW);
            GLES10.glLoadIdentity();
            GLES10.glTranslatef(0, 32, 0);
            java.nio.FloatBuffer corners = ByteBuffer.allocateDirect(32).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            corners.put(new float[] {0, 0, 64, 0, 0, 32, 64, 32}).position(0);
            GLES10.glEnableClientState(GLES10.GL_VERTEX_ARRAY);
            GLES10.glVertexPointer(2, GLES10.GL_FLOAT, 0, corners);
            GLES10.glColor4f(0, 1, 0, 1);
            GLES10.glDrawArrays(GLES10.GL_TRIANGLE_STRIP, 0, 4);
            must(EGL14.eglSwapBuffers(display, surface), "not shown");
            int error = GLES10.glGetError();
            must(error == 0, "error " + error);
            try (android.media.Image image = reader.acquireNextImage()) {
                android.media.Image.Plane plane = image.getPlanes()[0];
                StringBuilder seen = new StringBuilder();
                for (int y : new int[] {4, 28, 36, 60}) {
                    int at = y * plane.getRowStride() + 20 * plane.getPixelStride();
                    int r = plane.getBuffer().get(at) & 255, g = plane.getBuffer().get(at + 1) & 255;
                    seen.append(g > 200 && r < 50 ? 'g' : r > 200 && g < 50 ? 'r' : '?');
                }
                must("ggrr".contentEquals(seen), "it shows " + seen);
            }
            return version;
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface);
            EGL14.eglDestroyContext(display, context);
            reader.close();
        }
    }

    private String texture() throws Exception {
        AtomicReference<SurfaceTexture> got = new AtomicReference<>();
        CountDownLatch there = new CountDownLatch(1);
        TextureView view = onScreen(() -> {
            TextureView t = new TextureView(this);
            t.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
                    got.set(s);
                    there.countDown();
                }

                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}

                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
                    return true;
                }

                @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
            });
            mStage.removeAllViews();
            mStage.addView(t, new LinearLayout.LayoutParams(-1, -1));
            return t;
        });
        must(there.await(10, TimeUnit.SECONDS), "no surface; the window is "
                + (view.isHardwareAccelerated() ? "" : "not ") + "accelerated");
        draw(new Surface(got.get()));
        SystemClock.sleep(300);
        Bitmap seen = onScreen(view::getBitmap);
        must(seen != null && Color.green(seen.getPixel(5, 5)) > 200, "not seen");
        return "ok";
    }

    // ---------------------------------------------------------------- the web
    private final class Bridge {
        final CountDownLatch called = new CountDownLatch(1);
        volatile String said;

        @JavascriptInterface public void tell(String words) {
            said = words;
            called.countDown();
        }
    }

    private String webPage() throws Exception {
        Bridge bridge = new Bridge();
        WebView web = onScreen(() -> {
            WebView w = new WebView(this);
            w.getSettings().setJavaScriptEnabled(true);
            w.setWebViewClient(new WebViewClient());
            w.addJavascriptInterface(bridge, "phone");
            mStage.removeAllViews();
            mStage.addView(w, new LinearLayout.LayoutParams(-1, -1));
            w.loadDataWithBaseURL("https://example.org/", "<body style='background:#0a0;margin:0' dir=rtl><h1>שלום</h1>"
                    + "<script>phone.tell(document.querySelector('h1').offsetHeight + ' ' + [1,2,3].map(x => x * x))"
                    + "</script>", "text/html", "UTF-8", null);
            return w;
        });
        must(bridge.called.await(25, TimeUnit.SECONDS), "the page did not run");
        must(bridge.said.endsWith(" 1,4,9"), bridge.said);
        SystemClock.sleep(1500);
        int color = onScreen(() -> {
            Bitmap b = Bitmap.createBitmap(web.getWidth(), web.getHeight(), Bitmap.Config.ARGB_8888);
            web.draw(new Canvas(b));
            return b.getPixel(3, web.getHeight() - 3);
        });
        must(Color.green(color) > 150 && Color.red(color) < 60, "drawn as " + Integer.toHexString(color));
        return onScreen(() -> web.getSettings().getUserAgentString());
    }

    /**
     * Pages with maps have many pictures over each other; each has one stripe here, and all must be seen.
     * The page has the whole window: Chromium gives a page memory for twenty times its own size, rounded
     * to 5 MB, and tiles are 256 high at least, so in a low view fourteen layers have no room on a phone either.
     * The emulator of Google shows 0 and 4 of them there (tests/reference.sh); here it may not be fewer.
     */
    private String webLayers() throws Exception {
        String all = "g".repeat(14), across = webLayers(14, -1, true), down = webLayers(14, -1, false);
        int beside = webLayers(14, 120, true).replaceAll("[^g]", "").length();
        int below = webLayers(14, 120, false).replaceAll("[^g]", "").length();
        String low = beside + " and " + below + " in a page 120 high";
        must(across.equals(all) && down.equals(all), "the layers are " + across + " across and " + down + " down, " + low);
        must(below >= 4, "fewer than on a phone: " + low);
        return "all 14 both ways, " + low;
    }

    /** Android is a package too.  Players look at who signed it, to know the system from others that call them. */
    private String androidItself() throws Exception {
        PackageManager packages = getPackageManager();
        android.content.pm.PackageInfo info = packages.getPackageInfo("android",
                PackageManager.GET_SIGNATURES | PackageManager.GET_SIGNING_CERTIFICATES);
        must(info.signatures != null && info.signatures.length == 1, "nobody signed it");
        must(info.signingInfo != null && info.signingInfo.getApkContentsSigners()[0].equals(info.signatures[0]), "two answers");
        must(packages.checkSignatures("android", getPackageName()) == PackageManager.SIGNATURE_NO_MATCH, "it is of the same people");
        android.content.pm.ApplicationInfo app = packages.getApplicationInfo("android", 0);
        must(app.uid == android.os.Process.SYSTEM_UID && (app.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0, "its number is " + app.uid);
        String word = packages.getResourcesForApplication("android").getString(android.R.string.cancel);
        must(word.equals(getString(android.R.string.cancel)), "its word is " + word);
        return info.versionName + ", " + packages.getApplicationLabel(app) + ", " + app.sourceDir;
    }

    /** What libown.so (native/images.c) finds wrong, or null. */
    private static native String copyIntoImages(int version, int count);

    /** More textures of one buffer than any small table has room for, and each is written. */
    private String images() {
        System.loadLibrary("own");
        for (int version = 2; version <= 3; version++) {
            String wrong = copyIntoImages(version, 1025);
            must(wrong == null, "OpenGL ES " + version + ": " + wrong);
        }
        return "1025 textures of one buffer, in OpenGL ES 2 and 3";
    }

    /** Answers that apps build on, and that no phone leaves empty. */
    /** Asked for in the manifest: one with two others that it needs, and one that is nowhere. */
    private String sharedLibraries() throws Exception {
        java.util.List<String> there = java.util.Arrays.asList(getPackageManager().getSystemSharedLibraryNames());
        must(there.contains("android.test.runner") && there.contains("org.apache.http.legacy") && !there.contains("org.example.nowhere"), "there are " + there);
        // (Its own base class is in the second library, and the third is for both.)
        Class<?> runner = Class.forName("android.test.InstrumentationTestRunner");
        must(android.app.Instrumentation.class.isAssignableFrom(runner), "it is a " + runner.getSuperclass());
        ClassLoader of = runner.getClassLoader();
        must(of != Object.class.getClassLoader() && of != getClassLoader(), "it is in " + of);
        Class.forName("android.test.mock.MockContext");
        Class.forName("android.test.AndroidTestCase");
        try {
            throw new AssertionError("nobody asked for " + Class.forName("org.apache.http.client.methods.HttpGet"));
        } catch (ClassNotFoundException right) {
            return there.size() + " are there, and " + of;
        }
    }

    private String whatAPhoneSays() throws Exception {
        android.app.ActivityManager manager = getSystemService(android.app.ActivityManager.class);
        int memory = manager.getMemoryClass(), large = manager.getLargeMemoryClass();
        must(memory >= 128 && large >= memory && Math.abs(memory * 1048576L - Runtime.getRuntime().maxMemory()) <= 1 << 20, "memory " + memory + ", " + large
                + " of " + Runtime.getRuntime().maxMemory());
        // Sound
        AudioManager audio = getSystemService(AudioManager.class);
        String devices = "";
        android.media.AudioDeviceInfo speaker = null, microphone = null;
        for (android.media.AudioDeviceInfo one : audio.getDevices(AudioManager.GET_DEVICES_ALL)) {
            devices += one.getType() + (one.isSink() ? " out" : " in") + " " + java.util.Arrays.toString(one.getSampleRates()) + "; ";
            if (one.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && one.isSink()) speaker = one;
            if (one.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC && one.isSource()) microphone = one;
        }
        must(speaker != null && microphone != null, "devices for sound: " + devices);
        must(speaker.getChannelCounts().length > 0 && speaker.getEncodings().length > 0, "the speaker takes nothing");
        must(!audio.getMicrophones().isEmpty(), "no microphones");
        java.util.List<android.media.AudioDeviceInfo> talk = audio.getAvailableCommunicationDevices();
        must(talk.size() == 1 && talk.get(0).getId() == speaker.getId(), "to talk by: " + talk.size());
        must(audio.setCommunicationDevice(speaker) && audio.getCommunicationDevice() != null
                && audio.getCommunicationDevice().getId() == speaker.getId(), "the speaker is not taken for a talk");
        audio.clearCommunicationDevice();
        // The task of this screen
        java.util.List<android.app.ActivityManager.AppTask> tasks = manager.getAppTasks();
        must(tasks.size() == 1, tasks.size() + " tasks");
        android.app.ActivityManager.RecentTaskInfo task = tasks.get(0).getTaskInfo();
        must(getComponentName().equals(task.topActivity) && getComponentName().equals(task.baseActivity) && task.numActivities == 1
                && task.taskId == getTaskId() && task.isRunning, "the task is " + task);
        // What would wait for a service that is not there
        long start = SystemClock.elapsedRealtime();
        ConnectivityManager net = getSystemService(ConnectivityManager.class);
        Object wifi = ConnectivityManager.class.getMethod("getTetherableWifiRegexs").invoke(net);
        must(wifi != null && SystemClock.elapsedRealtime() - start < 2000, "the network it could give: " + (SystemClock.elapsedRealtime() - start) + " ms");
        whatServicesSay();
        shortcuts();
        return memory + " MB, " + large + " MB, " + devices;
    }

    private void whatServicesSay() throws Exception {
        android.os.UserManager users = getSystemService(android.os.UserManager.class);
        must(users.getUserProfiles().equals(java.util.List.of(android.os.Process.myUserHandle())), "the users are " + users.getUserProfiles());
        must(getSystemService(android.content.pm.LauncherApps.class).getProfiles().size() == 1, "no user has apps");
        must(users.isAdminUser() && !users.isManagedProfile(), "the user of the phone is not its own");
        must(users.getUserRestrictions() != null && users.getApplicationRestrictions(getPackageName()) != null
                && getSystemService(android.content.RestrictionsManager.class).getApplicationRestrictions() != null, "null for what is forbidden");
        android.net.wifi.WifiManager wifi = getSystemService(android.net.wifi.WifiManager.class);
        must(wifi.getMaxSignalLevel() >= 1 && wifi.calculateSignalLevel(-120) == 0 && wifi.calculateSignalLevel(-30) == wifi.getMaxSignalLevel(),
                "the levels of Wi-Fi: " + wifi.getMaxSignalLevel());
        must(wifi.getNetworkSuggestions().isEmpty(), "networks that nobody suggested");
        android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
        must(power.getLocationPowerSaveMode() == android.os.PowerManager.LOCATION_MODE_NO_CHANGE, "saving power takes the place away");
        Float severe = power.getThermalHeadroomThresholds().get(android.os.PowerManager.THERMAL_STATUS_SEVERE);
        must(severe == null || severe == 1, "too warm at " + severe);
        android.telephony.TelephonyManager phone = getSystemService(android.telephony.TelephonyManager.class);
        phone.getCellLocation();  // (null, or a place: it only may not throw)
        Object telecom = getSystemService(android.content.Context.TELECOM_SERVICE);
        must(telecom.getClass().getMethod("getRegisteredPhoneAccounts").invoke(telecom) != null, "null for the accounts to call with");
        must(getPackageManager().getBackgroundPermissionOptionLabel() != null, "null for the words of a permission");
        android.app.UiModeManager looks = getSystemService(android.app.UiModeManager.class);
        must(looks.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_NORMAL, "it is of kind " + looks.getCurrentModeType());
        must(looks.getCustomNightModeStart().isAfter(looks.getCustomNightModeEnd()), "the night is from " + looks.getCustomNightModeStart()
                + " to " + looks.getCustomNightModeEnd());
        android.app.WallpaperManager paper = android.app.WallpaperManager.getInstance(this);
        must(paper.getDesiredMinimumWidth() > 0 && paper.getDesiredMinimumHeight() > 0, "a picture for the background of no size");
        android.app.NotificationManager notices = getSystemService(android.app.NotificationManager.class);
        must(notices.getNotificationPolicy() != null && notices.getConsolidatedNotificationPolicy() != null, "null for what may be heard");
        must(!getSystemService(android.app.LocaleManager.class).getSystemLocales().isEmpty(), "the phone has no language");
        int bucket = getSystemService(android.app.usage.UsageStatsManager.class).getAppStandbyBucket();
        must(bucket > 0 && bucket <= android.app.usage.UsageStatsManager.STANDBY_BUCKET_ACTIVE, "the open app sleeps: " + bucket);
        android.view.Display screen = getDisplay();
        must(screen.getHdrCapabilities() != null && screen.getShape() != null
                && (Float) android.view.Display.class.getMethod("getHighestHdrSdrRatio").invoke(screen) >= 1, "the screen says nothing of itself");
        must("/sdcard".equals(System.getenv("EXTERNAL_STORAGE")) && android.os.Environment.getDownloadCacheDirectory().isDirectory(),
                "folders: " + System.getenv("EXTERNAL_STORAGE") + ", " + android.os.Environment.getDownloadCacheDirectory());
    }

    private android.content.pm.ShortcutInfo shortcut(String name, String label) {
        return new android.content.pm.ShortcutInfo.Builder(this, name).setShortLabel(label)
                .setIntent(new Intent(Intent.ACTION_VIEW, null, this, AgainActivity.class)).build();
    }

    private static Parcel say(IBinder to, String name, int code, Integer word) throws Exception {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        in.writeInterfaceToken(name);
        if (word != null) in.writeInt(word);
        must(to.transact(code, in, out, 0), name + " does not know " + code);
        in.recycle();
        out.setDataPosition(0);
        out.readException();
        return out;
    }

    /** Reads what is there, for so long, or until something came.  How many frames were told. */
    private static int readFrames(java.io.FileDescriptor from, long most, boolean first) throws Exception {
        int count = 0;
        byte[] event = new byte[224];
        for (long end = SystemClock.uptimeMillis() + most; SystemClock.uptimeMillis() < end;) {
            try {
                Os.read(from, event, 0, event.length);
                if (event[0] != 'n' || event[3] != 'v') continue;  // (what the test wrote itself)
                count++;
                if (first) return count;
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.EAGAIN) throw e;
                Thread.sleep(2);
            }
        }
        return count;
    }

    /** Native code that asked for every frame gets them again after a time in which it read none and its queue was full. */
    private interface Waiting {
        void once() throws Exception;
    }

    /** How long a wait takes in the middle of 60, in milliseconds. */
    private static double middle(Waiting what) throws Exception {
        long[] took = new long[60];
        for (int i = 0; i < took.length; i++) {
            long began = System.nanoTime();
            what.once();
            took[i] = System.nanoTime() - began;
        }
        java.util.Arrays.sort(took);
        return took[took.length / 2] / 1e6;
    }

    /** Who asks to be woken in a millisecond is not woken in ten: games, sound and drawing keep their time so. */
    private String shortWaits() throws Exception {
        double[] all = new double[5];
        all[0] = middle(() -> Thread.sleep(1));
        Object lock = new Object();
        all[1] = middle(() -> { synchronized (lock) { lock.wait(1); } });
        all[2] = middle(() -> java.util.concurrent.locks.LockSupport.parkNanos(1_000_000));
        android.system.StructPollfd none = new android.system.StructPollfd();
        java.io.FileDescriptor[] pipe = Os.pipe();
        none.fd = pipe[0]; none.events = (short) OsConstants.POLLIN;
        all[3] = middle(() -> Os.poll(new android.system.StructPollfd[] {none}, 1));
        android.os.HandlerThread thread = new android.os.HandlerThread("short waits");
        thread.start();
        android.os.Handler handler = new android.os.Handler(thread.getLooper());
        java.util.concurrent.Semaphore come = new java.util.concurrent.Semaphore(0);
        all[4] = middle(() -> { handler.postDelayed(come::release, 2); come.acquire(); });
        thread.quit();
        Os.close(pipe[0]); Os.close(pipe[1]);
        String told = String.format(java.util.Locale.ROOT, "sleep %.1f, wait %.1f, park %.1f, poll %.1f, message in two %.1f ms",
                all[0], all[1], all[2], all[3], all[4]);
        for (double one : all) must(one < 5, told);
        return told;
    }

    private String frameClock() throws Exception {
        if (!"engine".equals(android.os.Build.BRAND)) return "only here, as what is asked is not for apps";
        java.lang.reflect.Field all = Class.forName("engine.NativeServices").getDeclaredField("sAll");  // (Java code does not get those)
        all.setAccessible(true);
        IBinder screen = (IBinder) ((java.util.Map<?, ?>) all.get(null)).get("SurfaceFlingerAIDL");
        Parcel made = say(screen, "android.gui.ISurfaceComposer", 2, null);
        IBinder clock = made.readStrongBinder();
        made.recycle();  // (it holds the connection too)
        Parcel both = say(clock, "android.gui.IDisplayEventConnection", 1, null);
        must(both.readInt() == 1, "no channel");
        int later;
        try (ParcelFileDescriptor read = both.readFileDescriptor(); ParcelFileDescriptor write = both.readFileDescriptor()) {
            both.recycle();
            must(readFrames(read.getFileDescriptor(), 300, false) == 0, "it tells what nobody asked for");
            say(clock, "android.gui.IDisplayEventConnection", 2, 1);
            must(readFrames(read.getFileDescriptor(), 2000, true) == 1, "no frame is told");
            int full = 0;
            try {
                for (; full < 100_000; full++) Os.write(write.getFileDescriptor(), new byte[224], 0, 224);
                throw new Exception("the queue has no end, so this proves nothing");
            } catch (ErrnoException e) {
                must(e.errno == OsConstants.EAGAIN, "the full queue says " + e);
            }
            Thread.sleep(300);  // many frames that find no place
            readFrames(read.getFileDescriptor(), 100, false);
            later = readFrames(read.getFileDescriptor(), 1000, false);
            must(later >= 10, "after a full queue it told " + later + " frames in a second, and nobody asked again");
        }
        // Whoever has it no more: its clock ends too.
        java.lang.ref.WeakReference<IBinder> gone = new java.lang.ref.WeakReference<>(clock);
        clock = null;
        for (int i = 0; i < 40 && gone.get() != null; i++) {
            Runtime.getRuntime().gc();
            Thread.sleep(50);
        }
        must(gone.get() == null, "a connection that nobody has goes on");
        return later + " frames in a second after a full queue";
    }

    private void shortcuts() throws Exception {
        android.content.pm.ShortcutManager keeper = getSystemService(android.content.pm.ShortcutManager.class);
        int most = keeper.getMaxShortcutCountPerActivity();
        must(most >= 4 && keeper.getIconMaxWidth() >= 48 && !keeper.isRateLimitingActive(), most + " shortcuts of " + keeper.getIconMaxWidth());
        keeper.isRequestPinShortcutSupported();
        must(keeper.setDynamicShortcuts(java.util.List.of(shortcut("one", "One"), shortcut("two", "Two"))), "it takes no shortcuts");
        must(keeper.updateShortcuts(java.util.List.of(shortcut("two", "Second"), shortcut("none", "None"))), "it changes no shortcuts");
        keeper.pushDynamicShortcut(shortcut("three", "Three"));
        java.util.TreeMap<String, String> there = new java.util.TreeMap<>();
        for (android.content.pm.ShortcutInfo one : keeper.getDynamicShortcuts()) {
            there.put(one.getId(), one.getShortLabel() + " " + (one.getActivity() == null ? "of nobody" : one.getActivity().getShortClassName()));
        }
        must(there.equals(new java.util.TreeMap<>(java.util.Map.of("one", "One .ChecksActivity", "two", "Second .ChecksActivity", "three",
                "Three .ChecksActivity"))), "the shortcuts are " + there);
        java.util.List<android.content.pm.ShortcutInfo> many = new java.util.ArrayList<>();
        for (int i = 0; i <= most; i++) many.add(shortcut("many" + i, "Many"));
        try {
            keeper.setDynamicShortcuts(many);
            throw new Exception("it takes " + many.size() + " shortcuts");
        } catch (IllegalArgumentException e) {
            must(keeper.getDynamicShortcuts().size() == 3, "it refused them, and kept " + keeper.getDynamicShortcuts().size());
        }
        keeper.removeDynamicShortcuts(java.util.List.of("two"));
        must(keeper.getDynamicShortcuts().size() == 2, "it keeps what was removed");
        keeper.removeAllDynamicShortcuts();
        must(keeper.getDynamicShortcuts().isEmpty(), "it keeps all");
        java.util.List<android.content.pm.ShortcutInfo> fixed = keeper.getManifestShortcuts();
        must(fixed.size() == 1 && fixed.get(0).getId().equals("fixed") && "In the file".contentEquals(fixed.get(0).getShortLabel())
                && fixed.get(0).isDeclaredInManifest() && !fixed.get(0).isDynamic(), "the shortcuts in the file are " + fixed);
        // Only the home screen sees those of others.
        android.content.pm.LauncherApps home = getSystemService(android.content.pm.LauncherApps.class);
        must(!home.hasShortcutHostPermission(), "it says that this is the home screen");
        try {
            home.startShortcut(getPackageName(), "fixed", null, null, android.os.Process.myUserHandle());
            throw new Exception("it opens shortcuts for everybody");
        } catch (SecurityException e) {
            // as it should be
        }
        must(keeper.addDynamicShortcuts(java.util.List.of(shortcut("given", "While it was open"))), "it takes none after that");  // (tests/home.txt)
    }

    private final java.util.concurrent.LinkedBlockingQueue<java.util.Locale> mLanguages = new java.util.concurrent.LinkedBlockingQueue<>();

    @Override public void onConfigurationChanged(android.content.res.Configuration now) {
        super.onConfigurationChanged(now);
        mLanguages.add(now.getLocales().get(0));
    }

    /** One run chooses French for this app alone, and the next one finds it and gives it back. */
    /** Only for what its line in the manifest says. */
    public static final class Back extends Activity { }

    /** What manifests can say since Android 12 only. */
    private String newerManifest() throws Exception {
        android.os.LocaleList all = new android.app.LocaleConfig(this).getSupportedLocales();
        must(all != null && all.size() == 3 && all.indexOf(java.util.Locale.FRENCH) >= 0, "its languages: " + all);
        java.lang.reflect.Method back = android.content.pm.ActivityInfo.class.getMethod("isOnBackInvokedCallbackEnabled");
        for (Class<?> one : new Class<?>[] {Back.class, ChecksActivity.class}) {
            Object info = getPackageManager().getActivityInfo(new android.content.ComponentName(this, one), 0);
            must((boolean) back.invoke(info) == (one == Back.class), one + " goes back in the " + (one == Back.class ? "old" : "new") + " way");
        }
        return all.toLanguageTags();
    }

    private String ownLanguage() throws Exception {
        android.app.LocaleManager keeper = getSystemService(android.app.LocaleManager.class);
        java.util.Locale french = java.util.Locale.forLanguageTag("fr-FR"), phone = keeper.getSystemLocales().get(0);
        boolean kept = !keeper.getApplicationLocales().isEmpty();
        must(java.util.Locale.getDefault().equals(kept ? french : phone), "it speaks " + java.util.Locale.getDefault() + (kept ? " after French was chosen" : ""));
        java.util.Locale next = kept ? phone : french;
        mLanguages.clear();
        keeper.setApplicationLocales(kept ? android.os.LocaleList.getEmptyLocaleList() : new android.os.LocaleList(french));
        java.util.Locale heard = mLanguages.poll(10, java.util.concurrent.TimeUnit.SECONDS);
        must(next.equals(heard), "the screen hears of " + heard);
        android.os.LocaleList all = getApplicationContext().getResources().getConfiguration().getLocales();
        must(next.equals(all.get(0)) && all.size() == (kept ? 1 : 2) && phone.equals(all.get(all.size() - 1)), "the app has " + all);
        must(next.equals(getResources().getConfiguration().getLocales().get(0)) && next.equals(java.util.Locale.getDefault()), "it speaks "
                + java.util.Locale.getDefault());
        must(keeper.getApplicationLocales().size() == (kept ? 0 : 1) && phone.equals(keeper.getSystemLocales().get(0)), "chosen: "
                + keeper.getApplicationLocales() + ", the phone " + keeper.getSystemLocales());
        return kept ? "French was kept, and now it is " + phone + " again" : phone + ", and now " + french;
    }

    /** The tests say that this computer is at the Western Wall (tests/place.ps1). */
    private String whereItIs() throws Exception {
        android.location.LocationManager manager = getSystemService(android.location.LocationManager.class);
        for (String kind : new String[] {"", ".gps", ".network"}) {
            must(getPackageManager().hasSystemFeature("android.hardware.location" + kind), "no feature location" + kind);
        }
        must(checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") == PackageManager.PERMISSION_GRANTED, "it is not allowed");
        must(manager.isLocationEnabled(), "it is off");
        must(android.provider.Settings.Secure.getInt(getContentResolver(), "location_mode", 0) == 3, "the settings say that it is off");
        java.util.List<String> all = manager.getAllProviders();
        must(all.containsAll(java.util.List.of("gps", "network", "fused", "passive")), "providers " + all);
        must("fused".equals(manager.getBestProvider(new android.location.Criteria(), true)), "the best one is "
                + manager.getBestProvider(new android.location.Criteria(), true));
        must(manager.getProviderProperties("gps").hasAltitudeSupport(), "no height by gps");
        try {
            manager.requestLocationUpdates("nothing", 0, 0, l -> {}, getMainLooper());
            throw new Exception("a provider that is not there gives places");
        } catch (IllegalArgumentException e) {
            // That is right.
        }
        java.util.concurrent.LinkedBlockingQueue<android.location.Location> got = new java.util.concurrent.LinkedBlockingQueue<>(),
                heard = new java.util.concurrent.LinkedBlockingQueue<>();
        android.location.LocationListener listener = got::add, silent = heard::add;
        manager.requestLocationUpdates("passive", 0, 0, silent, getMainLooper());
        long start = SystemClock.elapsedRealtime();
        manager.requestLocationUpdates("gps", 1000, 0, listener, getMainLooper());
        android.location.Location first = got.poll(15, java.util.concurrent.TimeUnit.SECONDS);
        must(first != null, "no place came");
        long wait = SystemClock.elapsedRealtime() - start;
        must(Math.abs(first.getLatitude() - 31.7767) < 1e-6 && Math.abs(first.getLongitude() - 35.2345) < 1e-6, "it is at " + first);
        must("gps".equals(first.getProvider()) && first.getAccuracy() == 12.5f && first.hasAltitude() && first.getAltitude() == 735
                && !first.hasSpeed() && !first.hasBearing(), "what else it says: " + first);
        must(Math.abs(System.currentTimeMillis() - first.getTime()) < 20_000 && first.isComplete(), "its time is " + first);
        for (int i = 0; i < 2; i++) must(got.poll(10, java.util.concurrent.TimeUnit.SECONDS) != null, "place " + (i + 2) + " did not come");
        android.location.Location other = heard.poll(5, java.util.concurrent.TimeUnit.SECONDS);
        must(other != null && "passive".equals(other.getProvider()), "who only listens got " + other);
        manager.removeUpdates(listener);
        onScreen(() -> null);  // (what is on its way arrives)
        got.clear();
        must(got.poll(2500, java.util.concurrent.TimeUnit.MILLISECONDS) == null, "places come after the end");
        android.location.Location last = manager.getLastKnownLocation("network");
        must(last != null && Math.abs(last.getLatitude() - 31.7767) < 1e-6, "the last one is " + last);
        java.util.concurrent.CompletableFuture<android.location.Location> once = new java.util.concurrent.CompletableFuture<>();
        manager.getCurrentLocation("fused", null, getMainExecutor(), once::complete);
        android.location.Location now = once.get(15, java.util.concurrent.TimeUnit.SECONDS);
        must(now != null && "fused".equals(now.getProvider()), "the one of now is " + now);
        // By an intent, and only one.
        java.util.concurrent.LinkedBlockingQueue<Intent> told = new java.util.concurrent.LinkedBlockingQueue<>();
        android.content.BroadcastReceiver receiver = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                told.add(i);
            }
        };
        registerReceiver(receiver, new android.content.IntentFilter("org.example.checks.PLACE"), RECEIVER_NOT_EXPORTED);
        PendingIntent intent = PendingIntent.getBroadcast(this, 0, new Intent("org.example.checks.PLACE").setPackage(getPackageName()),
                PendingIntent.FLAG_MUTABLE);
        manager.requestLocationUpdates("gps", new android.location.LocationRequest.Builder(1000).setMaxUpdates(1).build(), intent);
        Intent by = told.poll(15, java.util.concurrent.TimeUnit.SECONDS);
        must(by != null && by.getParcelableExtra("location", android.location.Location.class) != null, "the intent is " + by);
        must(told.poll(2500, java.util.concurrent.TimeUnit.MILLISECONDS) == null, "more than one intent");
        unregisterReceiver(receiver);
        manager.removeUpdates(silent);
        // As on a phone without a service for addresses: it says that there is none, no address, and at once.
        start = SystemClock.elapsedRealtime();
        must(!android.location.Geocoder.isPresent(), "there is a service for addresses");
        java.util.List<android.location.Address> addresses = new android.location.Geocoder(this).getFromLocation(31.7767, 35.2345, 1);
        must(addresses.isEmpty() && SystemClock.elapsedRealtime() - start < 5000, "addresses: " + addresses);
        return "after " + wait + " ms, " + first;
    }

    /** What banks do with their screens.  Only the other side of the window knows whether it helps (tests/home.txt reads that). */
    private String secretScreen() throws Exception {
        onScreen(() -> {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            return null;
        });
        Thread.sleep(8000);
        onScreen(() -> {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            return null;
        });
        return "for 8 seconds";
    }

    private String forTheEye() throws Exception {
        onScreen(() -> {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            return null;
        });
        Thread.sleep(400);
        onScreen(() -> {
            must((getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0, "the window forgot it");
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            return null;
        });
        Thread.sleep(400);
        return "asked, and taken back";
    }

    /** What libown.so (native/hints.c) finds wrong, or null. */
    private static native String askForHints();

    /** Games tell how long their work takes.  Not every phone listens, but each one answers. */
    private String performanceHints() {
        System.loadLibrary("own");
        String wrong = askForHints();
        must(wrong == null, wrong);
        android.os.PerformanceHintManager hints = getSystemService(android.os.PerformanceHintManager.class);
        must(hints != null, "there is no manager");
        android.os.PerformanceHintManager.Session session = hints.createHintSession(new int[] {android.os.Process.myTid()}, 16_666_666);
        if (session != null) {
            session.reportActualWorkDuration(10_000_000);
            session.close();
        }
        return (session == null ? "no sessions" : "a session") + ", every " + hints.getPreferredUpdateRateNanos() + " ns";
    }

    // Bytes that look like instructions with gs, which the engine replaces: mov rax, gs:[rax + number].
    // The last one has only the first half of such an instruction, so the table of the switch would be the rest.
    private static volatile long[] sBytes = {0x3F909008408B4865L, 0x3F909010408B4865L, 0x3F909018408B4865L, 0x3F909020408B4865L, 0x808B486500000000L};

    /** Compiled code keeps its numbers and the tables of its switches next to it: they have to stay as they are. */
    private String compiledNumbers() throws Exception {
        long[] bytes = sBytes;
        double[] numbers = new double[5];
        for (int i = 0; i < 5; i++) numbers[i] = Double.longBitsToDouble(bytes[i]);
        for (int turn = 0; turn < 3; turn++) {
            for (int which = 0; which < 8; which++) {
                double with = 3.5 + turn;
                double expected = with * numbers[which & 3] + which * 100 + with * numbers[4] * 0x1p1010;
                double is = numbersOfCode(which, with);
                must(is == expected, "case " + which + ": " + Double.toHexString(is) + " instead of " + Double.toHexString(expected));
            }
        }
        boolean compiled = false;
        try (java.io.BufferedReader maps = new java.io.BufferedReader(new java.io.FileReader("/proc/self/maps"))) {
            for (String line; (line = maps.readLine()) != null; ) compiled |= line.contains("base.odex") && line.contains("r-x");
        }
        return compiled ? "compiled" : "not compiled yet";
    }

    private static double numbersOfCode(int which, double with) {
        double sum;
        switch (which) {
            case 0: sum = with * 0x1.09008408B4865p-6; break;
            case 1: sum = with * 0x1.09010408B4865p-6 + 100; break;
            case 2: sum = with * 0x1.09018408B4865p-6 + 200; break;
            case 3: sum = with * 0x1.09020408B4865p-6 + 300; break;
            case 4: sum = with * 0x1.09008408B4865p-6 + 400; break;
            case 5: sum = with * 0x1.09010408B4865p-6 + 500; break;
            case 6: sum = with * 0x1.09018408B4865p-6 + 600; break;
            case 7: sum = with * 0x1.09020408B4865p-6 + 700; break;
            default: return which;
        }
        return sum + with * -0x1.B4865p-1015 * 0x1p1010;
    }

    /** What pages draw themselves: in two dimensions, small and as large as a map, and with WebGL. */
    private String webDrawings() throws Exception {
        Bridge bridge = new Bridge();
        WebView web = onScreen(() -> {
            WebView w = new WebView(this);
            w.getSettings().setJavaScriptEnabled(true);
            w.addJavascriptInterface(bridge, "phone");
            addContentView(w, new ViewGroup.LayoutParams(-1, -1));
            w.loadDataWithBaseURL("https://example.org/", "<body style='margin:0;background:#fff'><script>"
                    + "const said = []; said.push = t => { console.log('drawing ' + t); return Array.prototype.push.call(said, t) };"
                    + "const make = (top, high, wide, tall) => {"
                    + "  const c = document.createElement('canvas'); c.width = wide; c.height = tall;"
                    + "  c.style.cssText = `position:fixed;left:0;width:100%;top:${top}%;height:${high}%`;"
                    + "  c.addEventListener('webglcontextcreationerror', e => said.push('error: ' + e.statusMessage));"
                    + "  document.body.append(c); return c };"
                    // Upper part: a large one, green over red, moved as maps do it.
                    + "const draw = () => {"
                    + "const large = make(10, 40, innerWidth, innerHeight), a = large.getContext('2d');"
                    + "large.style.willChange = 'transform';"
                    + "a.fillStyle = '#f00'; a.fillRect(0, 0, large.width, large.height);"
                    + "const tile = document.createElement('canvas'); tile.width = tile.height = 256;"
                    + "const t = tile.getContext('2d'); t.fillStyle = '#00c800'; t.fillRect(0, 0, 256, 256);"
                    + "for (let x = 0; x < large.width; x += 256) for (let y = 0; y < large.height; y += 256) a.drawImage(tile, x, y);"
                    + "said.push('2d: ' + [...a.getImageData(large.width / 2, large.height / 2, 1, 1).data]);"
                    // Lower part: a triangle that covers all, in both versions of WebGL.
                    + "['webgl', 'webgl2'].forEach((kind, i) => {"
                    + "  const g = make(50 + 20 * i, 20, 200, 100).getContext(kind, {preserveDrawingBuffer: true});"
                    + "  if (!g) { said.push(kind + ': none'); return }"
                    + "  const p = g.createProgram(), add = (type, code) => { const s = g.createShader(type); g.shaderSource(s, code);"
                    + "    g.compileShader(s); g.attachShader(p, s); if (!g.getShaderParameter(s, g.COMPILE_STATUS)) said.push(g.getShaderInfoLog(s)) };"
                    + "  add(g.VERTEX_SHADER, 'attribute vec2 a; void main() { gl_Position = vec4(a, 0, 1); }');"
                    + "  add(g.FRAGMENT_SHADER, 'precision mediump float; void main() { gl_FragColor = vec4(0, .8, 0, 1); }');"
                    + "  g.linkProgram(p); g.useProgram(p); g.bindBuffer(g.ARRAY_BUFFER, g.createBuffer());"
                    + "  g.bufferData(g.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), g.STATIC_DRAW);"
                    + "  const at = g.getAttribLocation(p, 'a'); g.enableVertexAttribArray(at); g.vertexAttribPointer(at, 2, g.FLOAT, false, 0, 0);"
                    + "  g.drawArrays(g.TRIANGLES, 0, 3); const o = new Uint8Array(4); g.readPixels(100, 50, 1, 1, g.RGBA, g.UNSIGNED_BYTE, o);"
                    + "  const d = g.getExtension('WEBGL_debug_renderer_info');"
                    + "  said.push(kind + ': ' + o + ' ' + g.getParameter(d ? d.UNMASKED_RENDERER_WEBGL : g.VERSION) + ' error ' + g.getError()) });"
                    + "requestAnimationFrame(() => requestAnimationFrame(() => phone.tell(said.join('; ')))) };"
                    // (A page can run before its view has a place, and then nothing in it has a size.)
                    + "const wait = () => innerWidth && innerHeight ? draw() : requestAnimationFrame(wait); wait();"
                    + "</script>", "text/html", "UTF-8", null);
            return w;
        });
        must(bridge.called.await(25, TimeUnit.SECONDS), "the page did not run");
        String seen = "";
        for (int i = 0; i < 10 && !seen.equals("ggg"); i++) {
            SystemClock.sleep(500);
            Bitmap all = screen(web);
            seen = "" + colour(all.getPixel(all.getWidth() / 2, all.getHeight() * 30 / 100))
                    + colour(all.getPixel(all.getWidth() / 2, all.getHeight() * 60 / 100))
                    + colour(all.getPixel(all.getWidth() / 2, all.getHeight() * 80 / 100));
        }
        onScreen(() -> {
            ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
            return null;
        });
        must(seen.equals("ggg"), "2d, WebGL and WebGL 2 are seen as " + seen + "; " + bridge.said);
        return bridge.said;
    }

    /** The stripes stand next to each other (across) or lie one below the other, away from the edges of the window. */
    private String webLayers(int layers, int high, boolean across) throws Exception {
        Bridge bridge = new Bridge();
        WebView web = onScreen(() -> {
            WebView w = new WebView(this);
            w.getSettings().setJavaScriptEnabled(true);
            w.addJavascriptInterface(bridge, "phone");
            addContentView(w, new ViewGroup.LayoutParams(-1, high));
            w.loadDataWithBaseURL("https://example.org/", "<body style='margin:0;background:#fff'><script>"
                    + "for (let i = 0; i < " + layers + "; i++) {"
                    + "  const d = document.createElement('div'), s = document.createElement('div');"
                    + "  d.style.cssText = 'position:fixed;inset:0;will-change:transform;background:repeating-linear-gradient(45deg,transparent 0 9px,rgba(0,0,0,.02) 9px 10px)';"
                    + "  const from = 10 + 80 * i / " + layers + ", wide = 80 / " + layers + ";"
                    + "  s.style.cssText = 'position:absolute;background:#00c800;' + (" + across
                    + " ? `top:0;bottom:0;left:${from}%;width:${wide}%` : `left:0;right:0;top:${from}%;height:${wide}%`);"
                    + "  d.append(s); document.body.append(d);"
                    + "}"
                    + "requestAnimationFrame(() => requestAnimationFrame(() => phone.tell(innerWidth + 'x' + innerHeight + ' of ' + devicePixelRatio)));"
                    + "</script>", "text/html", "UTF-8", null);
            return w;
        });
        must(bridge.called.await(25, TimeUnit.SECONDS), "the page did not run");
        String seen = "";
        for (int i = 0; i < 10 && !seen.equals("g".repeat(layers)); i++) {
            SystemClock.sleep(500);
            Bitmap all = screen(web);
            StringBuilder now = new StringBuilder();
            for (int n = 0; n < layers; n++) {
                float part = 0.1f + 0.8f * (2 * n + 1) / (2 * layers);
                now.append(colour(all.getPixel(Math.round(all.getWidth() * (across ? part : 0.5f)), Math.round(all.getHeight() * (across ? 0.5f : part)))));
            }
            seen = now.toString();
        }
        onScreen(() -> {
            ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
            return null;
        });
        return seen;
    }

    private String vibration() {
        Vibrator v = getSystemService(Vibrator.class);
        v.vibrate(VibrationEffect.createOneShot(10, 10));
        return v.hasVibrator() ? "yes" : "none";
    }

    /** Some apps run small programs of Android. */
    private String process() throws Exception {
        Process p = new ProcessBuilder("/system/bin/sh", "-c", "echo hello").redirectErrorStream(true).start();
        byte[] all = p.getInputStream().readAllBytes();
        must(new String(all).trim().equals("hello") && p.waitFor() == 0, "it said " + new String(all));
        p = Runtime.getRuntime().exec(new String[] {"getprop", "ro.build.version.sdk"});
        String sdk = new String(p.getInputStream().readAllBytes()).trim();
        must(sdk.equals(String.valueOf(android.os.Build.VERSION.SDK_INT)), "getprop said " + sdk);
        // The app sees which processes it has (some end their old ones so).
        p = new ProcessBuilder("ps").redirectErrorStream(true).start();
        String list = new String(p.getInputStream().readAllBytes());
        must(p.waitFor() == 0 && list.contains(" " + android.os.Process.myPid() + " "), "ps: " + p.waitFor() + " " + list);
        // One that falls says so by its end alone: what it writes is for the app, and nobody else may write there.
        p = new ProcessBuilder("sh", "-c", "echo before; kill -SEGV $$; echo after").redirectErrorStream(true).start();
        String said = new String(p.getInputStream().readAllBytes());
        must(p.waitFor() == 128 + 11 && said.equals("before\n"), "it fell with " + p.waitFor() + " and said " + said);
        return "ok";
    }

    private String exitReason() {
        return getSystemService(android.app.ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 1).size()
                + " reasons";
    }
}
