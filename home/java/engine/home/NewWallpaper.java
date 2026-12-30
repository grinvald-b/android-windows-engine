// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.provider.Settings;

import java.io.File;
import java.io.IOException;

/** An app gives a picture for the wallpaper (Walls.java, which looks whether it may).  It lies in the box of that app. */
public final class NewWallpaper extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        File file = new File("/data/system/boxes/" + intent.getStringExtra("app"), "wallpaper.new");
        Rect crop = (Rect) intent.getParcelableExtra("crop");
        PendingResult result = goAsync();
        new Thread(() -> {
            try {
                Settings.Global.putString(c.getContentResolver(), Tones.KEPT, Wallpaper.take(c, Uri.fromFile(file), crop));
                Tones.changed();
                HomeActivity.repaint();
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("home", "no wallpaper of it", e);
            } finally {
                if (!file.delete()) android.util.Log.i("home", "the app has it still: " + file);
                result.finish();
            }
        }, "wallpaper").start();
    }
}
