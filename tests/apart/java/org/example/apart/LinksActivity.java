// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.apart;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

/** A browser that wants to be the one that opens links.  (tests/box.ps1 is the person: no, and then yes.) */
public final class LinksActivity extends Activity {
    private RoleManager mRoles;
    private int mAsked;

    private static void print(boolean good, String line) {
        System.out.println((good ? "PASS " : "FAIL ") + "links: " + line);
        System.out.flush();
    }

    private String opens() {
        return getPackageManager().resolveActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com/")).addCategory(Intent.CATEGORY_BROWSABLE), 0)
                .activityInfo.packageName;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        mRoles = getSystemService(RoleManager.class);
        boolean before = mRoles.isRoleHeld(RoleManager.ROLE_BROWSER);
        if (getIntent().hasExtra("again")) {
            print(before && opens().equals(getPackageName()), "opened again, it is still the one: " + before + " " + opens());
            return;
        }
        print(mRoles.isRoleAvailable(RoleManager.ROLE_BROWSER) && !before && !mRoles.isRoleAvailable(RoleManager.ROLE_SMS), "there is the role, and it has it not: " + before);
        String wrote;
        try {
            wrote = "" + Settings.Global.putString(getContentResolver(), "engine_links", getPackageName());
        } catch (SecurityException e) {
            wrote = "refused";
        }
        print(wrote.equals("refused") && !mRoles.isRoleHeld(RoleManager.ROLE_BROWSER), "it cannot take it by itself: " + wrote);
        startActivityForResult(mRoles.createRequestRoleIntent(RoleManager.ROLE_SMS), 9);
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        boolean held = mRoles.isRoleHeld(RoleManager.ROLE_BROWSER);
        if (request == 9) {
            print(code == RESULT_CANCELED, "nobody becomes the app for messages: " + code);
        } else if (mAsked == 1) {
            print(code == RESULT_CANCELED && !held && !opens().equals(getPackageName()), "after no: " + code + " " + held + " " + opens());
        } else {
            print(code == RESULT_OK && held && opens().equals(getPackageName()), "after yes: " + code + " " + held + " " + opens());
            return;
        }
        mAsked++;
        startActivityForResult(mRoles.createRequestRoleIntent(RoleManager.ROLE_BROWSER), mAsked);
    }
}
