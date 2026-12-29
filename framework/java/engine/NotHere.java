// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

import java.util.Map;

/**
 * Screens that Android's own apps have on every phone and that this phone does not have.
 *
 * Apps open them without asking whether they are there, as the documents of Android let them.  The
 * person is told what is missing, and the app hears what it hears when somebody leaves such a screen
 * without choosing.  An app that asks beforehand (resolveActivity) gets the truth: nothing opens it.
 */
final class NotHere {
    private static final String[] CONTACTS = {"אפליקציית אנשי קשר", "app for contacts"}, CALENDAR = {"אפליקציית יומן", "app for a calendar"},
            WALLPAPERS = {"רקעים חיים", "live wallpapers"}, CERTIFICATES = {"תעודות אישיות", "personal certificates"},
            VPN = {"VPN של אפליקציות", "VPN by apps"}, CAMERA = {"אפליקציית מצלמה של הטלפון", "camera app of its own"},
            BLUETOOTH = {"Bluetooth", "Bluetooth"};
    private static final Map<String, String[]> ACTIONS = Map.ofEntries(
            Map.entry("android.app.action.ADD_DEVICE_ADMIN", new String[] {"מנהלי מכשיר", "device administrators"}),
            Map.entry("android.service.wallpaper.CHANGE_LIVE_WALLPAPER", WALLPAPERS),
            Map.entry("android.service.wallpaper.LIVE_WALLPAPER_CHOOSER", WALLPAPERS),
            Map.entry("android.intent.action.SET_WALLPAPER", WALLPAPERS),
            Map.entry("android.credentials.INSTALL", CERTIFICATES),
            Map.entry("android.bluetooth.adapter.action.REQUEST_ENABLE", BLUETOOTH),
            Map.entry("android.bluetooth.adapter.action.REQUEST_DISABLE", BLUETOOTH),
            Map.entry("android.bluetooth.adapter.action.REQUEST_DISCOVERABLE", BLUETOOTH),
            Map.entry("android.media.action.IMAGE_CAPTURE", CAMERA),
            Map.entry("android.media.action.VIDEO_CAPTURE", CAMERA),
            Map.entry("android.intent.action.RINGTONE_PICKER", new String[] {"רשימת צלצולים", "list of ringtones"}),
            Map.entry("android.app.role.action.REQUEST_ROLE", new String[] {"בחירה של אפליקציות ברירת מחדל", "choice of default apps"}));

    private static String[] what(Intent intent) {
        ComponentName part = intent.getComponent();
        if (part != null) return part.getPackageName().equals("com.android.vpndialogs") ? VPN : null;
        String action = String.valueOf(intent.getAction());
        String[] what = ACTIONS.get(action);
        if (what != null) return what;
        if (!action.equals(Intent.ACTION_PICK) && !action.equals(Intent.ACTION_INSERT) && !action.equals(Intent.ACTION_EDIT)
                && !action.equals(Intent.ACTION_INSERT_OR_EDIT)) return null;
        String about = intent.getType() + " " + intent.getData();
        if (about.matches("(?s)vnd\\.android\\.cursor\\.\\w+/(contact|raw_contact|person|phone|email|postal-address).*|.*content://(com\\.android\\.)?contacts\\b.*")) return CONTACTS;
        return about.matches("(?s)vnd\\.android\\.cursor\\.\\w+/event.*|.*content://com\\.android\\.calendar\\b.*") ? CALENDAR : null;
    }

    /** False: it is another intent. */
    static boolean open(Intent intent, Pick.Result result) {
        if (Certificates.open(intent, result)) return true;
        String[] what = what(intent);
        if (what == null) return false;
        Main.step("not here: " + what[1] + ", for " + intent);
        Main.post(() -> {
            Activity front = Activities.front();
            if (front == null || front.isFinishing()) {
                leave(intent, null, result);
                return;
            }
            Installer.dialog(front).setMessage(Installer.hebrew() ? "אין כאן " + what[0] + "." : "There is no " + what[1] + " here.")
                    .setPositiveButton(android.R.string.ok, null).setOnDismissListener(dialog -> leave(intent, null, result)).show();
        });
        return true;
    }

    /** `alias`: the certificate that was chosen, if that was the question. */
    static void leave(Intent intent, String alias, Pick.Result result) {
        Bundle extras = intent.getExtras();
        IBinder answer = extras == null || !"com.android.keychain.CHOOSER".equals(intent.getAction()) ? null : extras.getBinder("response");
        if (answer != null) {
            try {  // (This screen answers there and not by a result.)
                android.security.IKeyChainAliasCallback.Stub.asInterface(answer).alias(alias);
            } catch (Exception e) {
                System.err.println("engine: the app does not hear which certificate was chosen: " + e);
            }
        }
        result.give(alias == null ? Activity.RESULT_CANCELED : Activity.RESULT_OK, null);
    }

    private NotHere() {}
}
