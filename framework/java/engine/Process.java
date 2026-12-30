// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.ActivityManager;
import android.app.ApplicationErrorReport;
import android.content.pm.ConfigurationInfo;
import android.content.pm.IPackageDataObserver;
import android.content.res.Configuration;
import android.os.Debug;
import android.os.IBinder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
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

    @Kin.Shared
    List<ActivityManager.RunningAppProcessInfo> getRunningAppProcesses() {
        ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo(
                mPackages.mApp.processName, android.os.Process.myPid(), mPackages.own());
        getMyMemoryState(info);
        List<ActivityManager.RunningAppProcessInfo> result = new ArrayList<>();
        result.add(info);
        for (Kin.House house : Kin.houses()) {
            ActivityManager.RunningAppProcessInfo other = new ActivityManager.RunningAppProcessInfo(
                    house.name, house.pid(), mPackages.own());
            other.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE;
            other.uid = house.user();
            result.add(other);
        }
        return result;
    }

    void getMyMemoryState(ActivityManager.RunningAppProcessInfo out) {
        out.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        out.uid = mPackages.mApp.uid;
        out.lastTrimLevel = Pressure.low() ? android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL : 0;
    }

    void getMemoryInfo(ActivityManager.MemoryInfo out) {
        out.totalMem = out.advertisedMem = android.os.Process.getTotalMemory();
        out.availMem = android.os.Process.getFreeMemory();
        out.threshold = 200L << 20;
        out.lowMemory = out.availMem < out.threshold || Pressure.low();
    }

    /** How much memory processes take.  An app sees only itself, as on a phone. */
    Debug.MemoryInfo[] getProcessMemoryInfo(int[] pids) {
        Debug.MemoryInfo[] result = new Debug.MemoryInfo[pids.length];
        for (int i = 0; i < pids.length; i++) {
            result[i] = new Debug.MemoryInfo();
            if (pids[i] == android.os.Process.myPid()) measure(result[i]);
        }
        return result;
    }

    private static void measure(Debug.MemoryInfo info) {
        long all = 0;
        try {
            for (String line : Files.readAllLines(Paths.get("/proc/self/status"))) {
                if (line.startsWith("VmRSS:")) all = Long.parseLong(line.replaceAll("\\D", ""));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Runtime java = Runtime.getRuntime();
        info.dalvikPss = info.dalvikPrivateDirty = (int) (java.totalMemory() >> 10);
        info.nativePss = info.nativePrivateDirty = (int) (Debug.getNativeHeapAllocatedSize() >> 10);
        info.otherPss = info.otherPrivateDirty = (int) Math.max(0, all - info.dalvikPss - info.nativePss);
    }

    int checkPermission(String permission, int pid, int uid) {
        return Permissions.check(uid, permission);
    }

    int checkPermissionForDevice(String permission, int pid, int uid, int device) {
        return Permissions.check(uid, permission);
    }

    int checkUriPermission(android.net.Uri uri, int pid, int uid, int mode, int user, android.os.IBinder caller) {
        return Grants.check(uri, uid, mode);
    }

    int[] checkUriPermissions(java.util.List<android.net.Uri> uris, int pid, int uid, int mode, int user, android.os.IBinder caller) {
        return uris.stream().mapToInt(uri -> Grants.check(uri, uid, mode)).toArray();
    }

    int checkContentUriPermissionFull(android.net.Uri uri, int pid, int uid, int mode, int user) {
        return Grants.check(uri, uid, mode);
    }

    void grantUriPermission(android.app.IApplicationThread caller, String to, android.net.Uri uri, int mode, int user) {
        Grants.pass(to, uri, mode);
    }

    void revokeUriPermission(android.app.IApplicationThread caller, String to, android.net.Uri uri, int mode, int user) {
        Grants.take(to, uri, mode);
    }

    private void onlySystem() {
        if (!Installed.get(mPackages.mApp.packageName).system) throw new SecurityException("not a part of the system");
    }

    /** "Force stop" in the settings. */
    void forceStopPackage(String name, int user) {
        onlySystem();
        if (Shell.running(name) && !Shell.end(name)) throw new IllegalStateException(name + " goes on");
        Alarms.forget(name);
    }

    /** Whether an app is open: for the settings. */
    int getPackageProcessState(String name, String caller) {
        onlySystem();
        return Shell.running(name) ? ActivityManager.PROCESS_STATE_TOP : ActivityManager.PROCESS_STATE_NONEXISTENT;
    }

    /** An app deletes all its own data, or the settings do it for the person. */
    boolean clearApplicationUserData(String name, boolean keep, IPackageDataObserver observer, int user) {
        boolean own = mPackages.mApp.packageName.equals(name);
        if (!own && !Installed.get(mPackages.mApp.packageName).system) {
            throw new SecurityException("not a part of the system");
        }
        if (!own && Shell.running(name) && !Shell.end(name)) System.err.println("engine: " + name + " goes on while its data is deleted");
        boolean done = Installer.clear(name);
        if (own) Alarms.drop();
        else Alarms.forget(name);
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
