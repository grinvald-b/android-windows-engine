// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.AppOpsManager;
import android.content.pm.ApplicationInfo;
import android.os.Build;

/** IAppOpsService: what an app may do besides its permissions.  All but what follows is allowed. */
final class Operations {
    private static final int WRITE_SETTINGS = AppOpsManager.strOpToOp("android:write_settings"),
            OLD_STORAGE = AppOpsManager.strOpToOp("android:legacy_storage"),
            ALL_FILES = AppOpsManager.strOpToOp("android:manage_external_storage");

    private static int mode(int operation) {
        ApplicationInfo app = Packages.sThis.mApp;
        boolean system = (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        // (Default: as the permission says.  Nobody has the first one, and for the second the person has a page.)
        if (operation == WRITE_SETTINGS || operation == ALL_FILES) return system ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_DEFAULT;
        if (operation == OLD_STORAGE) return oldStorage(app) ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
        return AppOpsManager.MODE_ALLOWED;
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
}
