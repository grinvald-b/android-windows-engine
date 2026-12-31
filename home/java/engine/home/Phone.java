// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserHandle;

/** What only a part of the system may do; the SDK does not have it. */
final class Phone {
    static void permission(Context c, String app, String permission, boolean yes) {
        call(PackageManager.class, c.getPackageManager(), yes ? "grantRuntimePermission" : "revokeRuntimePermission",
                new Class<?>[] {String.class, String.class, UserHandle.class}, app, permission, Process.myUserHandle());
    }

    /** Whether this app may lock the screen (framework/java/engine/Admin.java). */
    static boolean admin(Context c, String app) {
        return (Boolean) call(android.app.admin.DevicePolicyManager.class, c.getSystemService(android.app.admin.DevicePolicyManager.class),
                "packageHasActiveAdmins", new Class<?>[] {String.class}, app);
    }

    /** The languages that the person chose for this app alone; an empty list: those of the phone. */
    static void languages(Context c, String app, android.os.LocaleList languages) {
        call(android.app.LocaleManager.class, c.getSystemService(android.app.LocaleManager.class), "setApplicationLocales",
                new Class<?>[] {String.class, android.os.LocaleList.class}, app, languages);
    }

    /** Deletes all data of an app. */
    static void clear(Context c, String app) {
        try {
            call(ActivityManager.class, c.getSystemService(ActivityManager.class), "clearApplicationUserData",
                    new Class<?>[] {String.class, Class.forName("android.content.pm.IPackageDataObserver")}, app, null);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ends an app at once.  It takes up to some seconds. */
    static void stop(Context c, String app) {
        call(ActivityManager.class, c.getSystemService(ActivityManager.class), "forceStopPackage", new Class<?>[] {String.class}, app);
    }

    static boolean runs(Context c, String app) {
        return (int) call(ActivityManager.class, c.getSystemService(ActivityManager.class), "getPackageImportance",
                new Class<?>[] {String.class}, app) < ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE;
    }

    // ---- The buttons of apps in the panel (framework/java/engine/Tiles.java).
    static void tilesOpen(Context c, String[] names, Runnable changed, Runnable away) {
        call(tiles(), null, "open", new Class<?>[] {Context.class, String[].class, Runnable.class, Runnable.class}, c, names, changed, away);
    }

    static void tilesClose() {
        call(tiles(), null, "close", new Class<?>[0]);
    }

    static void tileClick(String name) {
        call(tiles(), null, "click", new Class<?>[] {String.class}, name);
    }

    /** Its name, the line below it, its state (Tile.STATE_...) and its picture; or null, if it is gone. */
    static Object[] tileLook(String name) {
        return (Object[]) call(tiles(), null, "look", new Class<?>[] {String.class}, name);
    }

    private static Class<?> tiles() {
        try {
            return Class.forName("engine.Tiles");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object call(Class<?> type, Object target, String name, Class<?>[] types, Object... values) {
        try {
            return type.getMethod(name, types).invoke(target, values);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
        }
    }

    private Phone() {}
}
