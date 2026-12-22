// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;

import java.io.FileOutputStream;

/** Opens an app: engine.Main [options] app.apk [steps]. */
public final class Main {
    static boolean sVerbose;
    static String sLocale = "he-IL";
    private static Handler sHandler;

    static Handler handler() {
        return sHandler;
    }

    static void post(Runnable work) {
        sHandler.post(work);
    }

    public static void main(String[] words) throws Throwable {
        int at = 0;
        boolean window = false;
        for (; at < words.length && words[at].startsWith("--"); at++) {
            String[] option = words[at].substring(2).split("=", 2);
            switch (option[0]) {
                case "window": window = true; break;
                case "verbose": sVerbose = true; break;
                case "locale": sLocale = option[1]; break;
                case "size":
                    String[] size = option[1].split("x");
                    Screen.sWidth = Integer.parseInt(size[0]);
                    Screen.sHeight = Integer.parseInt(size[1]);
                    break;
                default: throw new IllegalArgumentException(words[at]);
            }
        }
        step("start");
        System.load("/system/lib64/libengine.so");
        int result = Native.start();
        if (result != 0) throw new IllegalStateException("the native framework did not start: " + result);
        step("native framework");
        Looper.prepareMainLooper();
        // TODO: tell the person, in a window of ours.
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            System.err.println("engine: the app stopped, thread " + thread.getName());
            error.printStackTrace();
            Runtime.getRuntime().halt(1);
        });
        sHandler = new Handler(Looper.getMainLooper());
        setTimeZone();
        if (window) Desktop.open();
        Hooks.install();
        Services.install();
        android.app.ActivityThread.initializeMainlineModules();
        Packages packages = new Packages(words[at++]);
        step("package " + packages.mPackage.packageName);
        Permissions.start(packages);
        Activities activities = new Activities(packages);
        Services.add("android.content.pm.IPackageManager", packages);
        Services.add("android.app.IActivityManager", activities);
        Services.add("android.app.IActivityManager", new Workers(packages));
        Services.add("android.app.IActivityManager", new Broadcasts(packages));
        Services.add("android.app.IActivityManager", new Process(packages));
        Services.add("android.app.job.IJobScheduler", new Jobs(packages));
        Services.add("android.app.IActivityTaskManager", activities);
        Services.add("android.app.IAlarmManager", new Broadcasts.Alarms());
        Services.add("android.app.INotificationManager", new Notices());
        Services.add("android.net.IConnectivityManager", new Connection());
        Services.add("android.media.metrics.IMediaMetricsManager", new Media());
        Services.add("android.os.storage.IStorageManager", new Storage());
        Services.add("android.permission.IPermissionManager", new Permissions());
        Services.add("android.app.IActivityClientController", activities);
        Services.add("android.hardware.input.IInputManager", new Inputs());
        Services.add("android.os.IUserManager", new Users());
        Services.add("android.view.IWindowManager", new Windows.Manager());
        Services.add("android.view.IWindowSession", new Windows.Session());
        Services.add("android.hardware.display.IDisplayManager", new Screen());
        sSteps = words;
        sStep = at;
        sHandler.postDelayed(Main::next, 50);
        Object thread = Native.make(Class.forName("android.app.ActivityThread"));
        Native.call(Native.method(thread.getClass(), "attach", boolean.class, long.class), thread, false, 0L);
        // (what ActivityThread.main does)
        Native.setStatic(thread.getClass(), "sMainThreadHandler", ((android.app.ActivityThread) thread).getHandler());
        Looper.loop();
    }

    private static void setTimeZone() throws android.system.ErrnoException {
        String zone = System.getenv("TZ"), windows = System.getenv("WINDOWS_TIMEZONE");
        if (zone == null && windows != null) {
            zone = android.icu.util.TimeZone.getIDForWindowsID(windows, java.util.Locale.forLanguageTag(sLocale).getCountry());
        }
        if (zone == null) zone = android.os.SystemProperties.get("persist.sys.timezone", "GMT");
        String name = zone;
        android.system.Os.setenv("TZ", name, true);  // for native code
        dalvik.system.RuntimeHooks.setTimeZoneIdSupplier(() -> name);
    }

    static void step(String what) {
        if (sVerbose) System.err.println("engine: " + System.nanoTime() / 1000000 % 1000000 + " " + what);
    }

    // ---------------------------------------------------------------- steps, for tests
    private static String[] sSteps;
    private static int sStep, sSeen = -1, sQuiet;

    /** Does the next step once the picture has not changed for a while. */
    private static void next() {
        if (sStep >= sSteps.length) return;
        sQuiet = Screen.sFrames == sSeen && sSeen > 0 ? sQuiet + 1 : 0;
        sSeen = Screen.sFrames;
        if (sQuiet >= 8) {
            sQuiet = 0;
            String[] step = sSteps[sStep++].split("=", 2);
            step(step[0]);
            try {
                switch (step[0]) {
                    case "shot":
                        try (FileOutputStream out = new FileOutputStream(step[1])) {
                            Windows.sPicture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                        }
                        break;
                    case "tap":
                        String[] place = step[1].split(",");
                        float x = Float.parseFloat(place[0]), y = Float.parseFloat(place[1]);
                        Windows.touch(MotionEvent.ACTION_DOWN, x, y, SystemClock.uptimeMillis());
                        sHandler.postDelayed(
                                () -> Windows.touch(MotionEvent.ACTION_UP, x, y, SystemClock.uptimeMillis()), 60);
                        break;
                    case "type":
                        for (int c : step[1].codePoints().toArray()) Windows.type(c, SystemClock.uptimeMillis());
                        break;
                    case "size":
                        String[] size = step[1].split("x");
                        Activities.sThis.resize(Integer.parseInt(size[0]), Integer.parseInt(size[1]), Screen.sDensity);
                        break;
                    case "quit":
                        System.exit(0);
                        break;
                    default: throw new IllegalArgumentException(step[0]);
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }
        sHandler.postDelayed(Main::next, 50);
    }

    private Main() {}
}
