// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.app.Activity;
import android.app.admin.DeviceAdminInfo;
import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/** An app that locks the screen, once the person made it an admin of the device (tests/box.ps1 is the person). */
public final class Admin extends DeviceAdminReceiver {
    static final int ASKED = 80;
    private static String sHeard = "";

    @Override public void onEnabled(Context context, Intent intent) {
        sHeard += "enabled ";
    }

    @Override public void onDisabled(Context context, Intent intent) {
        sHeard += "disabled ";
    }

    private static ComponentName name(Context context) {
        return new ComponentName(context, Admin.class);
    }

    private static boolean locks(DevicePolicyManager manager) {
        try {
            manager.lockNow();
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    /** One whose description is not that of an admin. */
    public static final class Broken extends DeviceAdminReceiver {
    }

    /** What nobody can be asked for: a part that the app does not have, and one that does not say what it wants to do. */
    static final String[] NONE = {"org.example.checks.Nobody", Broken.class.getName()};

    static void ask(Activity activity, int which) {
        activity.startActivityForResult(new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, which < NONE.length ? new ComponentName(activity, NONE[which]) : name(activity))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "To lock the screen"), ASKED);
    }

    /** What was not as on a phone: "" when nothing. */
    static String before(Activity activity) {
        DevicePolicyManager manager = activity.getSystemService(DevicePolicyManager.class);
        return (manager.isAdminActive(name(activity)) ? "an admin before it asked; " : "") + (locks(manager) ? "locks without being an admin; " : "");
    }

    static String refused(Activity activity, int which, int result) {
        DevicePolicyManager manager = activity.getSystemService(DevicePolicyManager.class);
        return (result != Activity.RESULT_CANCELED ? NONE[which] + " got a yes; " : "")
                + (manager.isAdminActive(new ComponentName(activity, NONE[which])) || manager.isAdminActive(name(activity)) ? "an admin after " + NONE[which] + "; " : "")
                + (locks(manager) ? "locks after " + NONE[which] + "; " : "");
    }

    static String after(Activity activity, int result) {
        DevicePolicyManager manager = activity.getSystemService(DevicePolicyManager.class);
        ComponentName name = name(activity);
        if (result != Activity.RESULT_OK || !manager.isAdminActive(name)) return "no admin after a yes: result " + result;
        String wrong = "";
        if (manager.getActiveAdmins() == null || !manager.getActiveAdmins().contains(name)) wrong += "not in the list of admins; ";
        if (!manager.hasGrantedPolicy(name, DeviceAdminInfo.USES_POLICY_FORCE_LOCK)) wrong += "may not lock; ";
        if (manager.hasGrantedPolicy(name, DeviceAdminInfo.USES_POLICY_WIPE_DATA)) wrong += "may wipe, and did not ask for it; ";
        if (!locks(manager)) wrong += "cannot lock; ";
        try {
            manager.wipeData(0);
            wrong += "wipes the device; ";
        } catch (SecurityException e) {
            // (only an owner may)
        }
        return wrong;
    }

    static void leave(Activity activity) {
        activity.getSystemService(DevicePolicyManager.class).removeActiveAdmin(name(activity));
    }

    static String left(Activity activity) {
        String wrong = before(activity);
        return sHeard.equals("enabled disabled ") ? wrong : wrong + "heard: " + sHeard;
    }
}
