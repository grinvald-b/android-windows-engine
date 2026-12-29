// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.AppOpsManager;
import android.app.SyncNotedAppOp;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;

import java.util.Set;

/**
 * IAppOpsService: what an app may do besides its permissions.
 *
 * What Android says about an operation before anybody decided on it is said here too: also that a few are
 * for tests or for one chosen app only.  An operation of a permission that the person gives is as the permission is.
 */
final class Operations {
    private static final int OLD_STORAGE = AppOpsManager.strOpToOp("android:legacy_storage");
    /** On a phone the person gives these on a page of the settings; here every app has them. */
    private static final Set<Integer> sGiven = Set.of(AppOpsManager.strOpToOp("android:system_alert_window"),
            AppOpsManager.strOpToOp("android:get_usage_stats"));

    private static int mode(int operation) {
        ApplicationInfo app = Packages.sThis.mApp;
        if ((app.flags & ApplicationInfo.FLAG_SYSTEM) != 0 || sGiven.contains(operation)) return AppOpsManager.MODE_ALLOWED;
        if (operation == OLD_STORAGE) return oldStorage(app) ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
        String permission = AppOpsManager.opToPermission(operation);
        if (permission != null && Permissions.group(permission) != null) {
            return Permissions.check(permission) == PackageManager.PERMISSION_GRANTED ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
        }
        return AppOpsManager.opToDefaultMode(operation);
    }

    /** Whether the app sees the shared storage as before Android 10: for those made then, or for 10 with a word in the manifest. */
    private static boolean oldStorage(ApplicationInfo app) {
        return app.targetSdkVersion < Build.VERSION_CODES.Q
                || app.targetSdkVersion == Build.VERSION_CODES.Q && app.hasRequestedLegacyExternalStorage();
    }

    int checkOperation(int operation, int uid, String app) {
        return mode(operation);
    }

    int checkOperationRaw(int operation, int uid, String app, String tag) {
        return mode(operation);
    }

    int checkOperationForDevice(int operation, int uid, String app, String tag, int device) {
        return mode(operation);
    }

    int checkOperationRawForDevice(int operation, int uid, String app, String tag, int device) {
        return mode(operation);
    }

    // An app writes down that it does something now.  Nobody keeps the list; the answer is the same as above.

    SyncNotedAppOp noteOperation(int operation, int uid, String app, String tag, boolean later, String why, boolean collect) {
        return new SyncNotedAppOp(mode(operation), operation, tag, app);
    }

    SyncNotedAppOp noteOperationForDevice(int operation, int uid, String app, String tag, int device, boolean later, String why,
            boolean collect) {
        return new SyncNotedAppOp(mode(operation), operation, tag, app);
    }

    SyncNotedAppOp startOperation(IBinder client, int operation, int uid, String app, String tag, boolean ifDefault, boolean later,
            String why, boolean collect, int flags, int chain) {
        return started(operation, app, tag, ifDefault);
    }

    SyncNotedAppOp startOperationForDevice(IBinder client, int operation, int uid, String app, String tag, int device,
            boolean ifDefault, boolean later, String why, boolean collect, int flags, int chain) {
        return started(operation, app, tag, ifDefault);
    }

    private static SyncNotedAppOp started(int operation, String app, String tag, boolean ifDefault) {
        int mode = mode(operation);
        return new SyncNotedAppOp(ifDefault && mode == AppOpsManager.MODE_DEFAULT ? AppOpsManager.MODE_ALLOWED : mode, operation, tag, app);
    }
}
