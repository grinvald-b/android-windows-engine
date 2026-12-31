// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;

import java.io.FileOutputStream;
import java.util.Map;

/** Opens an app: engine.Main [options] app.apk [steps]. */
public final class Main {
    static boolean sVerbose;
    static String sLocale = "he-IL";
    /** The number of the user that this app is, by which others know it too. */
    static int UID;
    /** The user of this process: that of the app, or for an isolated service one that has no rights. */
    private static int sUser;
    /** What to open, if not the first screen. */
    /** What the app is opened for, as Extras writes it, or null. */
    static String sIntent;
    /** Windows opened the app for what it does later (runtime/wake.cc), and nobody sees it. */
    static boolean sWoken;
    /** And it is the first time since the person came to the computer: the app hears what it hears when a phone has started. */
    static boolean sBooted;
    /** Another app wants something of this one, which was opened for that: it has to be there for others (Door.java). */
    static boolean sAsked;
    private static Handler sHandler;

    static Handler handler() {
        return sHandler;
    }

    static void post(Runnable work) {
        sHandler.post(work);
    }

    /** For tests and the log.  (Some apps put something of their own in the place of both, also of the files 1 and 2.) */
    static final java.io.PrintStream OUT = own(java.io.FileDescriptor.out, System.out), ERR = own(java.io.FileDescriptor.err, System.err);

    private static java.io.PrintStream own(java.io.FileDescriptor from, java.io.PrintStream otherwise) {
        try {
            return new java.io.PrintStream(new java.io.FileOutputStream(android.system.Os.dup(from)), true, "UTF-8");
        } catch (Exception e) {
            return otherwise;
        }
    }

    public static void main(String[] words) throws Throwable {
        int at = 0;
        boolean window = false, install = false;
        for (; at < words.length && words[at].startsWith("--"); at++) {
            String[] option = words[at].substring(2).split("=", 2);
            switch (option[0]) {
                case "window": window = true; break;
                case "verbose": sVerbose = true; break;
                case "software": Screen.sAccelerated = false; break;
                case "card": Screen.sAccelerated = null; break;
                case "intent":
                    sIntent = option[1];
                    break;
                case "waiting": sIntent = Shell.waiting(option[1]); break;
                case "woken": sWoken = true; break;
                case "booted": sBooted = true; break;
                case "asked": sAsked = true; break;
                case "pick": Pick.sAnswer = option[1]; break;
                case "process": Kin.sName = option[1]; break;
                case "install": install = true; break;  // and nothing more: the app has not run yet
                case "user": sUser = Integer.parseInt(option[1]); break;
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
        boolean named = !words[at].contains("/");
        int result = Native.start();
        if (result != 0) throw new IllegalStateException("the native framework did not start: " + result);
        step("native framework");
        Looper.prepareMainLooper();
        // (An app may put its own in place of the second one, and then only the first tells what happened.)
        Native.call(Native.method(Thread.class, "setUncaughtExceptionPreHandler", Thread.UncaughtExceptionHandler.class), null,
                Native.make(Class.forName("com.android.internal.os.RuntimeInit$LoggingHandler")));
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            System.err.println("engine: the app stopped, thread " + thread.getName());
            error.printStackTrace();
            if (Kin.sName == null) Shell.crashed(error);  // (only a service ended: the app is still there)
            Runtime.getRuntime().halt(1);
        });
        sHandler = new Handler(Looper.getMainLooper());
        setTimeZone();
        // (what RuntimeInit does before an app starts)
        libcore.content.type.MimeMap.setDefaultSupplier(android.content.type.DefaultMimeMapFactory::create);
        java.util.logging.LogManager.getLogManager().reset();
        new com.android.internal.logging.AndroidConfig();
        System.setProperty("http.agent", (String) Native.call(
                Native.method(com.android.internal.os.RuntimeInit.class, "getDefaultUserAgent"), null));
        // An app that is open already comes to the front instead.
        if (window && named && !Shell.own(words[at], sIntent)) Runtime.getRuntime().halt(0);
        final boolean first = Kin.sName == null;
        if (window) {
            Desktop.open();
            Watch.begin(3000);
        } else {
            Watch.begin(15000);  // (a test, which tells where it stands)
        }
        Hooks.install();
        Services.install();
        if (!first) Kin.join();
        Native.setServiceManager(new NativeServices());
        NativeServices.keep();
        android.app.ActivityThread.initializeMainlineModules();
        UID = Installed.user(named ? words[at] : Installed.read(new java.io.File(words[at]), false).packageName);
        if (sUser == 0) sUser = UID;
        becomeApp();
        Installer installer = new Installer();
        Installed app = installer.find(words[at++]);
        if (install) {
            step("installed " + app.app.packageName);
            Links.finish(10_000);
            Runtime.getRuntime().halt(0);
        }
        if (window && !named && !Shell.own(app.app.packageName, sIntent)) Runtime.getRuntime().halt(0);
        if (!window) Shell.name(app.app.packageName);  // (also in the later processes of an app: what is asked for it goes by its name)
        Packages packages = new Packages(app);
        String own = app.app.packageName;
        if (first) Notices.begin();
        Processor.become(app.app);
        if (first) new Thread(() -> {
            Pick.clean();
            if (!Shell.boxed()) Installer.tidy(own);
            if (own.equals("engine.home")) Links.ask();
        }, "clean").start();
        step("package " + packages.mPackage.packageName);
        if (window) Shell.nameForCrash(own, own);
        Permissions.start(packages);
        // As the zygote does: the C library makes no socket then, and asks for no name.
        if (!Rights.internet(app) || android.os.Process.isIsolated()) com.android.internal.net.NetworkUtilsInternal.setAllowNetworkingForProcess(false);
        Activities activities = new Activities(packages);
        Services.add("android.content.pm.IPackageManager", packages);
        Services.add("android.content.pm.IPackageInstaller", installer);
        Services.add("android.webkit.IWebViewUpdateService", new Web(packages));
        Services.add("android.content.pm.verify.domain.IDomainVerificationManager", new Links());
        Services.add("android.app.IActivityManager", activities);
        Services.add("android.app.IActivityManager", new Workers(packages));
        Services.add("android.app.IActivityManager", new Broadcasts(packages));
        Services.add("android.app.IActivityManager", new Process(packages));
        Services.add("android.app.IActivityManager", new Process.Facts());
        Services.add("android.app.job.IJobScheduler", new Jobs(packages));
        Services.add("android.accounts.IAccountManager", new Accounts(packages));
        Services.add("android.app.IActivityTaskManager", activities);
        Services.add("android.app.IActivityTaskManager", new Process.Facts());
        Services.add("android.app.IUiModeManager", new Look());
        Services.add("android.app.IAlarmManager", new Alarms());
        Services.add("android.app.INotificationManager", new Notices());
        Services.add("android.net.IConnectivityManager", new Connection());
        Services.add("android.security.IKeyChainService", new Certificates.Service());
        Services.add("com.android.net.IProxyService", new Proxies.Script());
        Services.add("android.net.wifi.IWifiManager", new Wifi());
        Services.add("android.net.nsd.INsdManager", new Neighbours());
        Services.add("android.app.role.IRoleManager", new Roles());
        Services.add("com.android.internal.statusbar.IStatusBarService", new Tiles.Bar());
        Services.add("android.media.metrics.IMediaMetricsManager", new Media());
        Audio audio = new Audio();
        Services.add("android.media.IAudioService", audio);
        Services.add("android.media.session.ISessionManager", new Sessions());
        Services.add("android.media.IMediaRouterService", new Routes(audio));
        Services.add("android.os.storage.IStorageManager", new Storage());
        Services.add("android.app.usage.IStorageStatsManager", new Storage.Stats(app.app));
        Services.add("android.app.ISearchManager", new Search(packages));
        Services.add("android.os.IDeviceIdleController", new Device.Idle());
        Services.add("android.permission.IPermissionManager", new Permissions());
        Services.add("android.permission.IPermissionChecker", new Permissions.Checker());
        Services.add("com.android.internal.app.IAppOpsService", new Operations());
        Services.add("android.app.IActivityClientController", activities);
        Services.add("android.system.keystore2.IKeystoreService", new Keys());
        Services.add("android.app.IUriGrantsManager", new Documents.Grants(app.app.packageName));
        Services.add("android.os.ISecurityStateManager", new Device.SecurityState());
        Services.add("android.os.IThermalService", new Device.Thermal());
        Services.add("android.view.accessibility.IAccessibilityManager", new Device.Marks());
        Services.add("android.net.ITetheringConnector", new Connection.Tether());
        Services.add("android.hardware.biometrics.IAuthService", new Who());
        for (String asks : new String[] {"android.service.gatekeeper.IGateKeeperService", "android.app.trust.ITrustManager",
                "com.android.internal.widget.ILockSettings", "android.view.IWindowManager"}) Services.add(asks, new Who.Lock());
        Services.add("android.print.IPrintManager", new Print());
        Services.add("android.app.admin.IDevicePolicyManager", new Admin());
        Services.add("android.os.IHintManager", new Device.Hints());
        Services.add("android.location.ILocationManager", new Places());
        NativeServices.put("performance_hint", Services.of(android.os.IHintManager.class).asBinder());
        Services.add("android.os.IPowerManager", new Device.Power());
        Services.add("android.os.IBatteryPropertiesRegistrar", new Battery());
        Services.add("com.android.internal.app.IBatteryStats", new Battery());
        Services.add("android.os.IDeviceIdentifiersPolicyService", new Device.Number());
        Services.add("com.android.internal.telephony.ITelephony", new Device.Radio());
        Services.add("com.android.internal.telephony.ISub", new Device.Sims());
        Services.add("android.net.INetworkStatsService", new Device.Traffic());
        Services.add("android.content.IClipboard", new Clipboard());
        Services.add("android.content.IContentService", new Content());
        Services.add("android.hardware.input.IInputManager", new Inputs());
        Users users = new Users();
        Services.add("android.os.IUserManager", users);
        Services.add("android.content.IRestrictionsManager", users);
        Services.add("android.content.pm.ILauncherApps", new ShortcutList.Host());
        Services.add("android.content.pm.IShortcutService", new Shortcuts(packages));
        Services.add("com.android.internal.appwidget.IAppWidgetService", new Widgets());
        Services.add("android.app.ILocaleManager", new Languages());
        Services.add("android.app.IWallpaperManager", new Walls());
        Services.add("com.android.internal.view.IInputMethodManager", new Keyboards());
        Autofill fills = new Autofill();
        Services.add("android.view.autofill.IAutoFillManager", fills);
        Services.add("android.app.IActivityTaskManager", fills);
        Services.add("android.app.usage.IUsageStatsManager", new Device.Usage());
        Services.add("android.view.IWindowManager", new Windows.Manager());
        Services.add("android.view.IWindowSession", new Windows.Session());
        Services.add("android.hardware.display.IDisplayManager", new Screen());
        Services.add("android.hardware.ICameraService", new Cameras());
        Services.add("android.speech.tts.ITextToSpeechManager", new Speech.Manager());
        android.security.keystore2.AndroidKeyStoreProvider.install();
        step("its classes: " + Faster.state(app.app.sourceDir));
        if (window) Faster.later();
        sSteps = words;
        sStep = at;
        sHandler.postDelayed(Main::next, 50);
        Object thread = Native.make(Class.forName("android.app.ActivityThread"));
        Native.call(Native.method(thread.getClass(), "attach", boolean.class, long.class), thread, false, 0L);
        // (what ActivityThread.main does)
        Native.setStatic(thread.getClass(), "sMainThreadHandler", ((android.app.ActivityThread) thread).getHandler());
        Looper.loop();
        throw new IllegalStateException("the main thread has nothing more to do");
    }

    /** Folders that belong to everybody, and then the rights of an app instead of those of the system. */
    private static void becomeApp() throws android.system.ErrnoException {
        if (android.system.Os.getuid() != 0) throw new IllegalStateException("started as user " + android.system.Os.getuid());
        // (For a box, the process outside has made them, and for a service the first process.)
        if (!Shell.boxed() && Kin.sName == null) for (String name : new String[] {"/data", "/data/cache", "/data/app", "/data/app-lib", "/data/app-staging", "/data/user",
                "/data/user/0", "/data/user_de", "/data/user_de/0", "/data/system", "/data/system/package_cache",
                "/data/system/permissions", Keys.FOLDER, "/storage", "/storage/emulated", "/storage/emulated/0"}) {
            new java.io.File(name).mkdirs();
            android.system.Os.chmod(name, 0777);
        }
        android.system.Os.setgid(sUser);
        // (Only the first process does the work of the system, for the others.)
        if (!Native.becomeApp(sUser, Kin.sName == null ? android.os.Process.SYSTEM_UID : sUser)) throw new IllegalStateException("not the user of an app");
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
        if (sVerbose) ERR.println("engine: " + System.nanoTime() / 1000000 % 1000000 + " " + what);
    }

    // ---------------------------------------------------------------- steps, for tests
    private static String[] sSteps;
    private static int sStep, sSeen = -1, sQuiet;
    private static long sSince;
    private static boolean sMoving;
    private static boolean sTelling;

    /** How long an app may show nothing before its first picture is taken as it is. */
    private static final int LONGEST_START = 60000;
    private static boolean sDrawn;
    private static String sField;  // the place for text that was touched just now
    private static long sWaits;
    private static final int MOST_PRESSES = 20;
    private static int sPresses;

    /**
     * An app may need long until it draws anything, and a window without a picture is quiet too.
     * If nothing comes, its empty picture is what the test sees.
     */
    private static boolean drawn() {
        if (sDrawn) return true;
        if (sWaits == 0) sWaits = SystemClock.uptimeMillis();
        final long waited = SystemClock.uptimeMillis() - sWaits;
        if (Windows.showsSomething()) {
            step("the first picture came after " + waited + " ms");
        } else if (waited < LONGEST_START) {
            return false;
        } else {
            step("no picture came in " + waited + " ms");
        }
        sWaits = 0;
        return sDrawn = true;
    }

    private static int[] sPoints;

    /** Every fourth point of the picture, both ways, or null while there is none. */
    private static int[] points() {
        synchronized (Layers.class) {
            if (Windows.sPicture == null) return null;
            final int wide = Windows.sPicture.getWidth() / 4, high = Windows.sPicture.getHeight() / 4;
            final int[] all = new int[wide * high];
            for (int i = 0; i < all.length; i++) all[i] = Windows.sPicture.getPixel(i % wide * 4, i / wide * 4);
            return all;
        }
    }

    /** How much of a picture has clearly another colour than before, from 0 to 1. */
    private static double moved(int[] before, int[] now) {
        if (before == null || now == null || before.length != now.length) return 0;
        int other = 0;
        for (int i = 0; i < now.length; i++) {
            int most = 0;
            for (int shift = 0; shift < 24; shift += 8) most = Math.max(most, Math.abs((before[i] >> shift & 255) - (now[i] >> shift & 255)));
            if (most > 24) other++;
        }
        return other / (double) now.length;
    }

    private static void press(float x, float y) {
        Windows.touch(MotionEvent.ACTION_DOWN, x, y, SystemClock.uptimeMillis());
        sHandler.postDelayed(() -> Windows.touch(MotionEvent.ACTION_UP, x, y, SystemClock.uptimeMillis()), 60);
    }

    /** Does the next step once the picture has not changed for a while. */
    private static void next() {
        if (sStep >= sSteps.length || Activities.sThis.resting()) return;
        if ((sSteps[sStep].startsWith("shot=") || sSteps[sStep].startsWith("explore=")) && !drawn()) {
            sHandler.postDelayed(Main::next, 250);
            return;
        }
        if (sSteps[sStep].startsWith("until=")) {  // something says these words
            if (sWaits == 0) sWaits = SystemClock.uptimeMillis();
            boolean late = SystemClock.uptimeMillis() - sWaits > LONGEST_START;
            if (late) OUT.println("FAIL until: nothing says " + sSteps[sStep].substring(6));
            if (late || Explore.find(sSteps[sStep].substring(6).replace('_', ' ')) != null) {
                sStep++;
                sWaits = 0;
            }
            sHandler.postDelayed(Main::next, 250);
            return;
        }
        if (sSteps[sStep].startsWith("written=")) {  // this file has something in it: what a terminal was told to do is done
            if (sWaits == 0) sWaits = SystemClock.uptimeMillis();
            String path = sSteps[sStep].substring(8);
            long waited = SystemClock.uptimeMillis() - sWaits;
            boolean there = new java.io.File(path).length() > 0;
            if (there || waited > LONGEST_START) {
                if (!there) OUT.println("FAIL written: nothing wrote " + path);
                step("written " + path + ": " + there + " after " + waited + " ms");
                sStep++;
                sWaits = 0;
            }
            sHandler.postDelayed(Main::next, 100);
            return;
        }
        if (sSteps[sStep].startsWith("while=")) {  // presses these words, until nothing says them any more: a guide of many pages
            if (!drawn()) {
                sHandler.postDelayed(Main::next, 250);
                return;
            }
            int[] there = null;
            for (String words : sSteps[sStep].substring(6).split(",")) {
                if (there == null) there = Explore.find(words.replace('_', ' '));
            }
            if (sWaits == 0 || there != null) sWaits = SystemClock.uptimeMillis();
            if (there != null && sPresses < MOST_PRESSES) {
                sPresses++;
                press(there[0], there[1]);
            } else if (there != null || SystemClock.uptimeMillis() - sWaits > 5000) {  // (the first page may come slowly)
                if (there != null) OUT.println("FAIL while: after " + sPresses + " times something still says " + sSteps[sStep].substring(6));
                step("while: pressed " + sPresses + " times");
                sPresses = 0;
                sWaits = 0;
                sStep++;
            }
            sHandler.postDelayed(Main::next, 700);
            return;
        }
        if (sSteps[sStep].startsWith("film=")) {  // a film plays: all the time the picture is another one.  At most so many seconds
            if (sWaits == 0) sWaits = SystemClock.uptimeMillis();
            final long waited = SystemClock.uptimeMillis() - sWaits;
            final int[] now = points();
            final boolean plays = moved(sPoints, now) > 0.1, late = waited > Long.parseLong(sSteps[sStep].substring(5)) * 1000;
            sPoints = now;
            if (plays || late) {
                if (plays) OUT.println("the film plays after " + waited + " ms"); else OUT.println("FAIL film: none plays after " + waited + " ms");
                sPoints = null;
                sWaits = 0;
                sStep++;
            }
            sHandler.postDelayed(Main::next, 1000);
            return;
        }
        sQuiet = Screen.sFrames == sSeen && sSeen > 0 ? sQuiet + 1 : 0;
        sSeen = Screen.sFrames;
        // (Some pictures move all the time.)
        if (sSince == 0) sSince = SystemClock.uptimeMillis();
        if (sQuiet >= 8 || sMoving || sSeen > 0 && SystemClock.uptimeMillis() - sSince > 8000) {
            sQuiet = 0;
            sSince = 0;
            String[] step = sSteps[sStep++].split("=", 2);
            step(step[0]);
            if (sTelling && sWaits == 0 && step[0].matches("press|field|tap|long|key|quit")) {
                OUT.println("before " + String.join("=", step) + " texts: " + Explore.texts());
            }
            try {
                switch (step[0]) {
                    case "shot":
                        synchronized (Layers.class) { try (FileOutputStream out = new FileOutputStream(step[1])) {
                            Windows.sPicture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                        } }
                        break;
                    case "moving":  // a film: no step waits until the picture is quiet
                        sMoving = true;
                        break;
                    case "telling":  // from now on it says before each touch and key what is on the screen
                        sTelling = true;
                        break;
                    case "press":  // what says these words, with "_" for a space
                    case "field":  // the first, second... place for text on the screen
                    case "tap":
                        int[] there = step[0].equals("tap") ? null : step[0].equals("field") ? Explore.field(Integer.parseInt(step[1]))
                                : Explore.find(step[1].replace('_', ' '));
                        if (there == null && !step[0].equals("tap")) {
                            // (A person waits too until it comes: a page that is read from a disk or another computer.)
                            if (sWaits == 0) sWaits = SystemClock.uptimeMillis();
                            if (SystemClock.uptimeMillis() - sWaits < 8000) {
                                sStep--;
                                sHandler.postDelayed(Main::next, 250);
                                return;
                            }
                            sWaits = 0;
                            OUT.println("FAIL " + step[0] + ": nothing " + (step[0].equals("press") ? "says " : "to write in is number ") + step[1]);
                            break;
                        }
                        sWaits = 0;
                        String[] place = step[1].split(",");
                        float x = there != null ? there[0] : Float.parseFloat(place[0]);
                        float y = there != null ? there[1] : Float.parseFloat(place[1]);
                        press(x, y);
                        sField = step[0].equals("field") ? step[1] : null;
                        break;
                    case "long":
                        int[] named = Character.isDigit(step[1].charAt(0)) ? null : Explore.find(step[1].replace('_', ' '));
                        if (named == null && !Character.isDigit(step[1].charAt(0))) {
                            OUT.println("FAIL long: nothing says " + step[1]);
                            break;
                        }
                        String[] spot = step[1].split(",");
                        float left = named != null ? named[0] : Float.parseFloat(spot[0]), top = named != null ? named[1] : Float.parseFloat(spot[1]);
                        Windows.touch(MotionEvent.ACTION_DOWN, left, top, SystemClock.uptimeMillis());
                        sHandler.postDelayed(
                                () -> Windows.touch(MotionEvent.ACTION_UP, left, top, SystemClock.uptimeMillis()), 700);
                        sHandler.postDelayed(Main::next, 1000);
                        return;
                    case "swipe":
                        String[] way = step[1].split(",");
                        float[] p = new float[4];
                        for (int i = 0; i < 4; i++) p[i] = Float.parseFloat(way[i]);
                        for (int i = 0; i <= 12; i++) {
                            int n = i;
                            sHandler.postDelayed(() -> Windows.touch(n == 0 ? MotionEvent.ACTION_DOWN : n == 12
                                    ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE, p[0] + (p[2] - p[0]) * Math.min(n, 11) / 11,
                                    p[1] + (p[3] - p[1]) * Math.min(n, 11) / 11, SystemClock.uptimeMillis()), 16 * i);
                        }
                        sHandler.postDelayed(Main::next, 700);
                        return;
                    case "key":
                        boolean control = step[1].startsWith("ctrl+");  // key=ctrl+29 chooses all, as Ctrl+A
                        int meta = control ? android.view.KeyEvent.META_CTRL_ON | android.view.KeyEvent.META_CTRL_LEFT_ON : 0;
                        for (int action = 0; action < 2; action++) {
                            Windows.key(action, Integer.parseInt(control ? step[1].substring(5) : step[1]), meta, 0, 0, SystemClock.uptimeMillis());
                        }
                        break;
                    case "compile":  // as it is done by itself in a window
                        new Thread(() -> {
                            Faster.make();
                            sHandler.post(Main::next);
                        }, "compile").start();
                        return;
                    case "explore":
                        Explore.run(step[1], Main::next);
                        return;
                    case "texts":
                        OUT.println("texts at " + System.currentTimeMillis() + ": " + Explore.texts());
                        break;
                    case "shapes":
                        Services.shapes();
                        break;
                    case "memory":
                        Explore.measure();
                        break;
                    case "low":  // as if Windows had hardly any memory left
                        Pressure.tell();
                        break;
                    case "web":  // what the web pages of the app hold
                        Explore.web();
                        break;
                    case "moves":  // who draws again and again, though nobody touches anything
                        final int frames = Screen.sFrames;
                        Explore.moves(who -> {
                            OUT.println("moves: " + (Screen.sFrames - frames) + " pictures in a second" + who);
                            next();
                        });
                        return;
                    case "calls":  // who calls ViewRootImpl.scheduleTraversals, for example
                        Calls.watch(step[1], 700, who -> {
                            OUT.println("calls of " + step[1] + ":" + who);
                            next();
                        });
                        return;
                    case "layers": {  // no more layers of windows than this are left, and their pictures are gone too
                        System.gc();
                        System.runFinalization();
                        int layers = Layers.count();
                        step((layers <= Integer.parseInt(step[1]) ? "layers: " : "FAIL more layers than " + step[1] + ": ") + layers);
                        break;
                    }
                    case "threads":  // where all of them are, and the screens
                        Activities.sThis.tell();
                        for (Map.Entry<Thread, StackTraceElement[]> t : Thread.getAllStackTraces().entrySet()) {
                            StringBuilder text = new StringBuilder("thread " + t.getKey().getName() + " " + t.getKey().getState());
                            for (StackTraceElement at : t.getValue()) text.append("\n    ").append(at);
                            step(text.toString());
                        }
                        break;
                    case "wait":
                        sHandler.postDelayed(Main::next, Integer.parseInt(step[1]));
                        return;
                    case "type":
                        // (Something of the app may lie over the place for text, and then nobody writes there.)
                        if (sField != null && !Explore.writes()) OUT.println("FAIL field: it cannot be written in number " + sField);
                        sField = null;
                        for (int c : step[1].codePoints().toArray()) Windows.type(c, SystemClock.uptimeMillis());
                        break;
                    case "size":
                        String[] size = step[1].split("x");
                        Activities.sThis.resize(Integer.parseInt(size[0]), Integer.parseInt(size[1]), Screen.sDensity);
                        break;
                    case "quit":  // as a person closes the window
                        Activities.sThis.close(false);
                        return;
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
