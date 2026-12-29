// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;

/**
 * The list of accounts that a phone shows for an app (android.accounts.ChooseTypeAndAccountActivity).  It is a screen of
 * whoever makes the accounts and not of the app that asks: that one learns only of the account that the person chose.
 */
public final class Stage extends Activity {
    static boolean means(ComponentName name) {
        return name != null && name.getPackageName().equals("android") && name.getClassName().startsWith("android.accounts.");
    }

    static ActivityInfo info(ApplicationInfo app) {
        ActivityInfo info = new ActivityInfo();
        info.name = Stage.class.getName();
        info.packageName = app.packageName;
        info.applicationInfo = app;
        info.processName = app.processName;
        info.enabled = true;
        info.theme = android.R.style.Theme_DeviceDefault_DayNight;
        info.configChanges = -1;  // (it has nothing but the list)
        return info;
    }

    @Override protected void onCreate(Bundle before) {
        super.onCreate(before);
        // (The list opens over the screen that is in front, and that is this one from now on.)
        Intent asked = getIntent();
        Main.post(() -> Accounts.sThis.choose(getCallingPackage(), asked, (code, data) -> {
            setResult(code, data);
            finish();
        }));
    }
}
