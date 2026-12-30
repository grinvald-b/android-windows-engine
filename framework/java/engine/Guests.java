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
 * Apps that serve all others.  Android's own two keep the people and the appointments (keeps()).  The others are
 * Google's services, as microG makes them: free software that apps take for "Google
 * Play services".  Whoever wants them installs them in the store.
 *
 * As on a phone they are apps with processes of their own, each in its box, and other apps talk to them (Door.java).
 * Only whom these packages are of is said here.
 */
final class Guests {
    static final String SERVICES = "com.google.android.gms", STORE = "com.android.vending";
    /** SHA-256 of the certificate of the microG project. */
    private static final String KEY = "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165";
    /** Android's own, out of its image: contacts and calendars that all apps share, each with the permission of the person. */
    private static final java.util.Set<String> KEEPERS = java.util.Set.of("com.android.providers.contacts", "com.android.providers.calendar");
    private static List<Installed> sAll = List.of();
    private static long sLooked;

    /** Those that are installed.  Of the apps of the engine itself only three need them: the home screen, for the accounts in its settings, the contacts and the calendar. */
    static synchronized List<Installed> all() {
        long now = SystemClock.uptimeMillis();
        if (sLooked != 0 && now - sLooked < 5000 || Packages.sThis == null) return sAll;
        sLooked = now;
        String own = Packages.sThis.mPackage.packageName;
        if (own.startsWith("engine.") && !own.equals("engine.home") && !own.equals("engine.contacts") && !own.equals(Dates.APP)) return sAll;
        List<Installed> found = new ArrayList<>();
        for (String name : new String[] {SERVICES, STORE}) {
            Installed app = name.equals(own) ? null : Installed.get(name);
            if (app != null && trusted(app)) found.add(app);
        }
        for (String name : KEEPERS) {
            Installed app = name.equals(own) ? null : Installed.get(name);
            if (keeps(app)) found.add(app);
        }
        return sAll = found;
    }

    static Installed get(String name) {
        for (Installed app : all()) if (app.app.packageName.equals(name)) return app;
        return null;
    }

    static boolean has(String name) {
        return get(name) != null;
    }

    /** Whether it is one of Android's own keepers.  They are where no app can write. */
    static boolean keeps(Installed app) {
        return app != null && app.system && KEEPERS.contains(app.app.packageName);
    }

    /** Android's own keepers, and our apps for the people and the appointments that they keep: what these may do is not asked. */
    static boolean ofPhone(Installed app) {
        return keeps(app) || app != null && app.system && (app.app.packageName.equals("engine.contacts") || app.app.packageName.equals(Dates.APP));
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

    private Guests() {}
}
