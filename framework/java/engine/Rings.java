// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/**
 * The list of sounds for a call, a message or an alarm.  On a phone it is a screen of Android's own, which apps
 * open with ACTION_RINGTONE_PICKER; here it is a window over the app that asks.  What is touched is heard.
 */
final class Rings {
    private Rings() {}

    static boolean means(Intent intent) {
        return RingtoneManager.ACTION_RINGTONE_PICKER.equals(intent.getAction()) && intent.getComponent() == null && intent.getPackage() == null;
    }

    static ResolveInfo found() {
        ResolveInfo found = new ResolveInfo();
        ActivityInfo info = found.activityInfo = new ActivityInfo();
        info.packageName = "android";
        info.name = Rings.class.getName();
        info.exported = info.enabled = true;
        info.nonLocalizedLabel = "Android";
        info.applicationInfo = Packages.sThis.mApp;
        found.match = android.content.IntentFilter.MATCH_CATEGORY_EMPTY;
        found.isDefault = true;
        return found;
    }

    /** False: it is another intent. */
    static boolean open(Intent intent, Pick.Result result) {
        if (!means(intent)) return false;
        Main.post(() -> {
            Activity front = Activities.front();
            if (front == null || front.isFinishing()) {
                result.give(Activity.RESULT_CANCELED, null);
            } else {
                show(front, intent, result);
            }
        });
        return true;
    }

    private static String word(String name) {
        Resources android = Resources.getSystem();
        return android.getString(android.getIdentifier(name, "string", "android"));
    }

    private static void show(Activity front, Intent intent, Pick.Result result) {
        int type = intent.getIntExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL);
        if (type == -1) type = RingtoneManager.TYPE_ALL;
        boolean alarm = type == RingtoneManager.TYPE_ALARM, note = type == RingtoneManager.TYPE_NOTIFICATION;
        List<String> names = new ArrayList<>();
        List<Uri> places = new ArrayList<>();
        if (intent.getBooleanExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)) {
            Uri usual = (Uri) intent.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI);
            names.add(word("ringtone_default"));
            places.add(usual != null ? usual : alarm ? Settings.System.DEFAULT_ALARM_ALERT_URI
                    : note ? Settings.System.DEFAULT_NOTIFICATION_URI : Settings.System.DEFAULT_RINGTONE_URI);
        }
        if (intent.getBooleanExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)) {
            names.add(word("ringtone_silent"));
            places.add(null);
        }
        RingtoneManager all = new RingtoneManager((Context) front);
        all.setType(type);
        Cursor sounds = all.getCursor();
        for (int i = 0; i < sounds.getCount(); i++) {
            Uri place = all.getRingtoneUri(i);  // (moves the cursor there)
            names.add(sounds.getString(RingtoneManager.TITLE_COLUMN_INDEX));
            places.add(place);
        }
        Uri before = (Uri) intent.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI);
        int[] chosen = {-1};
        for (int i = 0; i < places.size() && chosen[0] < 0; i++) if (same(before, places.get(i))) chosen[0] = i;
        CharSequence title = intent.getCharSequenceExtra(RingtoneManager.EXTRA_RINGTONE_TITLE);
        if (title == null) title = word(alarm ? "ringtone_picker_title_alarm" : note ? "ringtone_picker_title_notification" : "ringtone_picker_title");
        AudioAttributes use = new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).setUsage(alarm
                ? AudioAttributes.USAGE_ALARM : note ? AudioAttributes.USAGE_NOTIFICATION : AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build();
        Ringtone[] heard = {null};
        Intent[] answer = {null};
        AlertDialog dialog = Installer.dialog(front).setTitle(title)
                .setSingleChoiceItems(names.toArray(new String[0]), chosen[0], (d, which) -> {
                    chosen[0] = which;
                    if (heard[0] != null) heard[0].stop();
                    heard[0] = places.get(which) == null ? null : RingtoneManager.getRingtone(front, places.get(which));
                    if (heard[0] == null) return;
                    heard[0].setAudioAttributes(use);
                    heard[0].play();
                })
                .setPositiveButton(android.R.string.ok, (d, which) -> {
                    // (Nothing was chosen, also not before: as silent, like Android's own.)
                    answer[0] = new Intent().putExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, chosen[0] < 0 ? null : places.get(chosen[0]));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (heard[0] != null) heard[0].stop();
                    result.give(answer[0] == null ? Activity.RESULT_CANCELED : Activity.RESULT_OK, answer[0]);
                }).create();
        dialog.show();
        if (chosen[0] > 0) dialog.getListView().setSelection(chosen[0]);
    }

    /** An app may have kept the address with the name of the sound behind it (?title=..&canonical=1). */
    private static boolean same(Uri a, Uri b) {
        if (a == null || b == null) return a == b;
        return a.buildUpon().clearQuery().build().equals(b.buildUpon().clearQuery().build());
    }
}
