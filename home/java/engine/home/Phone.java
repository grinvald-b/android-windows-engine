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

    /** Deletes all data of an app. */
    static void clear(Context c, String app) {
        try {
            call(ActivityManager.class, c.getSystemService(ActivityManager.class), "clearApplicationUserData",
                    new Class<?>[] {String.class, Class.forName("android.content.pm.IPackageDataObserver")}, app, null);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void call(Class<?> type, Object target, String name, Class<?>[] types, Object... values) {
        try {
            type.getMethod(name, types).invoke(target, values);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
        }
    }

    private Phone() {}
}
