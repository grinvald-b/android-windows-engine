// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.AppOpsManager;
import android.content.pm.ApplicationInfo;

/** IAppOpsService: what an app may do besides its permissions.  All but what follows is allowed. */
final class Operations {
    private static final int WRITE_SETTINGS = 23;  // AppOpsManager.OP_WRITE_SETTINGS

    private static int mode(int operation) {
        boolean system = (Packages.sThis.mApp.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        // (Default: as the permission says, and nobody has that one.)
        return operation == WRITE_SETTINGS && !system ? AppOpsManager.MODE_DEFAULT : AppOpsManager.MODE_ALLOWED;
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
