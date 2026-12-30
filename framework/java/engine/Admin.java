// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.ActivityThread;
import android.app.admin.DeviceAdminInfo;
import android.app.admin.DeviceAdminReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * IDevicePolicyManager: apps that the person made an admin of the device.
 *
 * What such an app may do in this version of Android, unless it owns the device (which no app can here), is to lock the
 * screen; here that is the screen of the computer.  All else that admins once did is refused to them on a phone too.
 * The person is asked as for a permission (Permissions.java), and the answer is kept with the others.
 */
final class Admin {
    /** The name of the answer, and the permission that only the system has: it marks the part of an app that is told. */
    static final String GROUP = "admin", PERMISSION = "android.permission.BIND_DEVICE_ADMIN";

    private static String own() {
        return Packages.sThis.mPackage.packageName;
    }

    /** What that part of this app says of itself; null if it is none that can be an admin. */
    private static DeviceAdminInfo info(ComponentName who) {
        if (who == null || !who.getPackageName().equals(own())) return null;
        Context app = ActivityThread.currentApplication();
        ResolveInfo found = new ResolveInfo();
        try {
            ActivityInfo part = app.getPackageManager().getReceiverInfo(who, PackageManager.GET_META_DATA);
            if (!PERMISSION.equals(part.permission)) return null;
            found.activityInfo = part;
            return new DeviceAdminInfo(app, found);
        } catch (PackageManager.NameNotFoundException | org.xmlpull.v1.XmlPullParserException | java.io.IOException e) {
            Main.step(who.flattenToShortString() + " cannot be an admin: " + e);
            return null;
        }
    }

    /** An app wants to be one: ACTION_ADD_DEVICE_ADMIN. */
    static void ask(Activity activity, ComponentName who, IntConsumer done) {
        if (info(who) == null) {
            done.accept(Activity.RESULT_CANCELED);
            return;
        }
        if (Permissions.said(own(), GROUP)) {  // (it is one: a phone only shows that)
            done.accept(Activity.RESULT_OK);
            return;
        }
        Permissions.askFor(activity, GROUP, yes -> {
            if (yes) Broadcasts.sThis.tell(new Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED).setComponent(who));
            done.accept(yes ? Activity.RESULT_OK : Activity.RESULT_CANCELED);
        });
    }

    boolean isAdminActive(ComponentName who, int user) {
        return who != null && Permissions.said(own(), GROUP) && info(who) != null;
    }

    boolean packageHasActiveAdmins(String app, int user) {
        return Permissions.said(app, GROUP);
    }

    List<ComponentName> getActiveAdmins(int user) {
        List<ComponentName> all = new ArrayList<>();
        for (PackageParser.Activity one : (List<PackageParser.Activity>) Packages.sThis.mPackage.receivers) {
            if (isAdminActive(one.getComponentName(), user)) all.add(one.getComponentName());
        }
        return all.isEmpty() ? null : all;
    }

    boolean hasGrantedPolicy(ComponentName who, int policy, int user) {
        if (!isAdminActive(who, user)) throw new SecurityException("No active admin " + who);
        return info(who).usesPolicy(policy);
    }

    void removeActiveAdmin(ComponentName who, int user) {
        if (!isAdminActive(who, user)) return;
        Permissions.giveUp(GROUP);
        Broadcasts.sThis.tell(new Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_DISABLED).setComponent(who));
    }

    void lockNow(int flags, String app, boolean parent) {
        List<ComponentName> all = getActiveAdmins(0);
        if (all != null) for (ComponentName one : all) {
            if (!info(one).usesPolicy(DeviceAdminInfo.USES_POLICY_FORCE_LOCK)) continue;
            if (!Shell.lock()) throw new IllegalStateException("Windows did not lock the screen");
            return;
        }
        throw new SecurityException("No active admin of " + own() + " for policy #" + DeviceAdminInfo.USES_POLICY_FORCE_LOCK);
    }

    /** No admin here asks more of a password than there is. */
    boolean isActivePasswordSufficient(String app, int user, boolean parent) {
        return true;
    }

    /** Only an owner of the device may. */
    void wipeDataWithReason(String app, int flags, String reason, boolean parent, boolean factoryReset) {
        throw new SecurityException(own() + " does not own this device");
    }
}
