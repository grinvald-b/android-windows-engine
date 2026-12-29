// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityThread;
import android.app.Application;
import android.app.LoadedApk;
import android.content.ContentProvider;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ProviderInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.res.CompatibilityInfo;
import android.os.Bundle;
import android.os.SystemClock;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Google's services, as microG makes them: free software that apps take for "Google
 * Play services".  Whoever wants them installs them in the store.
 *
 * On a phone they are processes of their own, which apps talk to.  Here each app has one
 * process and nobody else in it, so these two run in the process of the app that asks
 * them, with data that all processes share.  Nothing else ever runs there.
 */
final class Guests {
    static final String SERVICES = "com.google.android.gms", STORE = "com.android.vending";
    /** SHA-256 of the certificate of the microG project. */
    private static final String KEY = "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165";
    private static final Map<String, Boolean> sReady = new HashMap<>();
    private static List<Installed> sAll = List.of();
    private static long sLooked;

    /** Those that are installed.  An app of the engine itself needs none. */
    static synchronized List<Installed> all() {
        long now = SystemClock.uptimeMillis();
        if (sLooked != 0 && now - sLooked < 5000 || Packages.sThis == null) return sAll;
        sLooked = now;
        String own = Packages.sThis.mPackage.packageName;
        if (own.startsWith("engine.")) return sAll;
        List<Installed> found = new ArrayList<>();
        for (String name : new String[] {SERVICES, STORE}) {
            Installed app = name.equals(own) ? null : Installed.get(name);
            if (app == null || !trusted(app)) continue;
            if (app.app.uid != Main.UID) {
                app.app.uid = Main.UID;
                try {
                    Packages.prepare(app);
                } catch (Exception e) {
                    System.err.println("engine: " + name + " is not ready: " + e);
                    continue;
                }
            }
            found.add(app);
        }
        return sAll = found;
    }

    static Installed get(String name) {
        for (Installed app : all()) if (app.app.packageName.equals(name)) return app;
        return null;
    }

    /** Whether they run in processes of their own (Door.java).  Until all of their parts can, a setting for tests. */
    static boolean apart() {
        return "1".equals(Store.get("global", "engine_apart"));
    }

    static boolean has(String name) {
        return get(name) != null;
    }

    /** Only microG itself gets this place, and not whoever takes its name. */
    static boolean trusted(Installed app) {
        String name = app.app.packageName;
        if (!name.equals(SERVICES) && !name.equals(STORE)) return false;
        Signature[] by = app.pkg.mSigningDetails == null ? null : app.pkg.mSigningDetails.signatures;
        if (by == null || by.length != 1) return false;
        String key = hash(by[0].toByteArray());
        if (key.equals(KEY)) return true;
        Main.step(name + " is not of microG: " + key);
        return false;
    }

    private static String hash(byte[] data) {
        try {
            StringBuilder text = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) text.append(String.format("%02x", b));
            return text.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- as whom apps see them
    /** The certificate of Google that microG names in its manifest: apps look for it before they ask anything. */
    private static Signature shown(Installed app) {
        Bundle facts = app.pkg.mAppMetaData;
        Object text = facts == null ? null : facts.get("fake-signature");
        if (!(text instanceof String)) return null;
        try {
            return new Signature((String) text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static void dress(PackageInfo info, long flags) {
        Installed app = info == null ? null : get(info.packageName);
        Signature shown = app == null ? null : shown(app);
        if (shown == null) return;
        Signature[] all = {shown};
        if ((flags & PackageManager.GET_SIGNATURES) != 0) info.signatures = all;
        if ((flags & PackageManager.GET_SIGNING_CERTIFICATES) == 0) return;
        try {
            info.signingInfo = Native.make(SigningInfo.class, new android.content.pm.SigningDetails(all, 2));
        } catch (Exception e) {
            System.err.println("engine: " + e);
        }
    }

    /** The certificates of an app, as others see it. */
    static Signature[] signatures(Installed app) {
        Signature shown = get(app.app.packageName) == null ? null : shown(app);
        if (shown != null) return new Signature[] {shown};
        Signature[] by = app.pkg.mSigningDetails == null ? null : app.pkg.mSigningDetails.signatures;
        return by == null ? new Signature[0] : by;
    }

    static boolean signed(Installed app, byte[] certificate, int kind) {
        for (Signature one : signatures(app)) {
            if (kind == PackageManager.CERT_INPUT_RAW_X509 && java.util.Arrays.equals(one.toByteArray(), certificate)) return true;
            if (kind != PackageManager.CERT_INPUT_RAW_X509) {
                StringBuilder text = new StringBuilder();
                for (byte b : certificate) text.append(String.format("%02x", b));
                if (hash(one.toByteArray()).equals(text.toString())) return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- how they run
    private static LoadedApk loaded(Installed app) {
        return ActivityThread.currentActivityThread().getPackageInfoNoCheck(
                Packages.sThis.getApplicationInfo(app.app.packageName, 0, 0));
    }

    /**
     * Before a part of a guest runs: makes its Application and its content providers, which
     * for the app itself the start of the process does.  Comes to the main thread before
     * what is sent there afterwards.
     */
    static void prepare(String name) {
        if (!has(name)) return;
        synchronized (sReady) {
            if (sReady.containsKey(name)) return;
        }
        if (android.os.Looper.getMainLooper().isCurrentThread()) begin(name);
        else Main.post(() -> begin(name));
    }

    private static void begin(String name) {
        synchronized (sReady) {
            if (sReady.put(name, true) != null) return;
        }
        Installed app = get(name);
        if (app == null) return;
        Main.step("with " + name + " " + app.pkg.mVersionName);
        ActivityThread thread = ActivityThread.currentActivityThread();
        try {
            LoadedApk loaded = loaded(app);
            Application application = application(thread, loaded);
            List<ProviderInfo> providers = Packages.sThis.providers(app);
            Native.call(Native.method(ActivityThread.class, "installContentProviders", Context.class, List.class),
                    thread, application, providers);
            thread.getInstrumentation().callApplicationOnCreate(application);
        } catch (Exception e) {
            // The app goes on without it.
            System.err.println("engine: " + name + " did not start");
            e.printStackTrace();
        }
    }

    /**
     * As LoadedApk.makeApplicationInner, but the rules for the network stay those of the app itself.  Android has
     * one set of them in a process: it takes the more lenient of two apps, and stops the process if they cannot
     * be made one ("conflicting per-domain rules").  On a phone the services are not in this process at all, so
     * they must neither loosen the rules of the app nor stop it.
     */
    private static Application application(ActivityThread thread, LoadedApk loaded) throws ReflectiveOperationException {
        java.lang.reflect.Field own = Native.field(LoadedApk.class, "mApplication");
        Application made = (Application) own.get(loaded);
        if (made != null) return made;
        Class<?> contexts = Native.named("android.app.ContextImpl");
        Context context = (Context) Native.call(Native.method(contexts, "createAppContext", ActivityThread.class, LoadedApk.class),
                null, thread, loaded);
        String name = loaded.getApplicationInfo().className;
        made = thread.getInstrumentation().newApplication(loaded.getClassLoader(), name == null ? "android.app.Application" : name, context);
        Native.call(Native.method(contexts, "setOuterContext", Context.class), context, made);
        Native.call(Native.method(ActivityThread.class, "addApplication", Application.class), thread, made);
        own.set(loaded, made);
        Map<String, Application> all = (Map<String, Application>) Native.field(LoadedApk.class, "sApplications").get(null);
        synchronized (all) {
            all.put(loaded.getPackageName(), made);
        }
        return made;
    }

    /** As prepare(), and returns once it is done. */
    static void prepareNow(String name) {
        if (!has(name)) return;
        if (android.os.Looper.getMainLooper().isCurrentThread()) {
            begin(name);
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        Main.post(() -> {
            begin(name);
            done.countDown();
        });
        try {
            if (!done.await(20, TimeUnit.SECONDS)) System.err.println("engine: " + name + " takes long");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- who asks
    /** The guest whose code called, or null: then it was the app, or the engine. */
    static String caller() {
        List<Installed> all = all();
        if (all.isEmpty()) return null;
        ClassLoader boot = Object.class.getClassLoader();
        List<Class<?>> stack = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .walk(frames -> frames.<Class<?>>map(StackWalker.StackFrame::getDeclaringClass)
                        .collect(java.util.stream.Collectors.toList()));
        for (Class<?> one : stack) {
            ClassLoader loader = one.getClassLoader();
            if (loader == null || loader == boot || java.lang.reflect.Proxy.isProxyClass(one)) continue;
            for (Installed app : all) {
                for (ClassLoader l = loader; l != null && l != boot; l = l.getParent()) {
                    if (l == loaded(app).getClassLoader()) return app.app.packageName;
                }
            }
            return null;
        }
        return null;
    }

    private Guests() {}
}
