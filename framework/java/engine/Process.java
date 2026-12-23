// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityManager;
import android.app.ApplicationErrorReport;
import android.content.pm.ConfigurationInfo;
import android.content.pm.IPackageDataObserver;
import android.content.res.Configuration;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.List;

/** The part of IActivityManager about the process of the app. */
final class Process {
    private final Packages mPackages;

    Process(Packages packages) {
        mPackages = packages;
    }

    /** Asked for at two services. */
    static final class Facts {
        ConfigurationInfo getDeviceConfigurationInfo() {
            ConfigurationInfo info = new ConfigurationInfo();
            info.reqTouchScreen = Configuration.TOUCHSCREEN_FINGER;
            info.reqKeyboardType = Configuration.KEYBOARD_QWERTY;
            info.reqNavigation = Configuration.NAVIGATION_NONAV;
            info.reqGlEsVersion = 0x30000;
            return info;
        }
    }

    List<ActivityManager.RunningAppProcessInfo> getRunningAppProcesses() {
        ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo(
                mPackages.mApp.processName, android.os.Process.myPid(), new String[] {mPackages.mApp.packageName});
        getMyMemoryState(info);
        List<ActivityManager.RunningAppProcessInfo> result = new ArrayList<>();
        result.add(info);
        return result;
    }

    void getMyMemoryState(ActivityManager.RunningAppProcessInfo out) {
        out.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        out.uid = mPackages.mApp.uid;
    }

    void getMemoryInfo(ActivityManager.MemoryInfo out) {
        out.totalMem = out.advertisedMem = android.os.Process.getTotalMemory();
        out.availMem = android.os.Process.getFreeMemory();
        out.threshold = 200L << 20;
        out.lowMemory = out.availMem < out.threshold;
    }

    int checkPermission(String permission, int pid, int uid) {
        return Permissions.check(permission);
    }

    int checkPermissionForDevice(String permission, int pid, int uid, int device) {
        return Permissions.check(permission);
    }

    /** An app deletes all its own data, or the settings do it for the person. */
    boolean clearApplicationUserData(String name, boolean keep, IPackageDataObserver observer, int user) {
        boolean own = mPackages.mApp.packageName.equals(name);
        if (!own && !Installed.get(mPackages.mApp.packageName).system) {
            throw new SecurityException("not a part of the system");
        }
        boolean done = Installer.clear(name);
        try {
            if (observer != null) observer.onRemoveCompleted(name, done);
        } catch (Exception e) {
            System.err.println("engine: " + e);
        }
        if (own) Main.post(() -> Activities.exit());
        return done;
    }

    boolean handleApplicationWtf(IBinder app, String tag, boolean system,
            ApplicationErrorReport.ParcelableCrashInfo crash, int pid) {
        System.err.println("engine: wtf " + tag + ": " + crash.exceptionMessage);
        return false;
    }

    void handleApplicationCrash(IBinder app, ApplicationErrorReport.ParcelableCrashInfo crash) {
        System.err.println("engine: the app crashed: " + crash.stackTrace);
    }
}
