// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.app.UiModeManager;
import android.content.res.Configuration;

/** IUiModeManager: light or dark. */
final class Look {
    private static String own() {
        return "engine_night_" + Packages.sThis.mApp.packageName;
    }

    /** What the app shows: as was chosen in the app itself, or else as all others. */
    static int night() {
        String chosen = Packages.sThis == null ? null : Store.get("secure", own());
        return "2".equals(chosen) ? Configuration.UI_MODE_NIGHT_YES : "1".equals(chosen) ? Configuration.UI_MODE_NIGHT_NO : all();
    }

    void setApplicationNightMode(int mode) {
        Store.set("secure", own(), mode == UiModeManager.MODE_NIGHT_YES ? "2" : mode == UiModeManager.MODE_NIGHT_NO ? "1" : null);
        Main.post(Look::refresh);
    }

    /** As the person chose in the settings, or else as Windows is. */
    private static int all() {
        String chosen = Store.get("secure", "ui_night_mode");
        boolean dark = "2".equals(chosen) || !"1".equals(chosen) && "1".equals(System.getenv("WINDOWS_DARK"));
        return dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
    }

    static float text() {
        try {
            return Math.max(0.7f, Math.min(2, Float.parseFloat(String.valueOf(Store.get("system", "font_scale")))));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    /** How much heavier than usual all words are; 300 is what a phone takes for "bold text". */
    static int weight() {
        return "300".equals(Store.get("secure", "font_weight_adjustment")) ? 300 : 0;
    }

    private static String sBefore = now();

    private static String now() {
        return night() + " " + text() + " " + weight() + " " + Languages.again().toLanguageTags();
    }

    /** The settings may have changed: by this app or another one, or while the window was behind others. */
    static void refresh() {
        String now = now();
        if (now.equals(sBefore)) return;
        sBefore = now;
        Activities.configure();
    }

    /** (On a phone "auto" means by the sun.  Here it is as Windows is, so the answer is what there is now.) */
    int getNightMode(int display) {
        return all() == Configuration.UI_MODE_NIGHT_YES ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO;
    }

    /** The hours of the night if somebody chose none, in millionths of a second. */
    long getCustomNightModeStart() {
        return 22 * 3600 * 1000000L;
    }

    long getCustomNightModeEnd() {
        return 6 * 3600 * 1000000L;
    }

    void setNightMode(int mode) {
        if ((Packages.sThis.mApp.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) {
            // As on a phone that keeps it for its settings.  (Apps have setApplicationNightMode for themselves.)
            Main.step("the app may not change night mode for all");
            return;
        }
        Store.set("secure", "ui_night_mode", String.valueOf(mode));
    }

    int getCurrentModeType(int display) {
        return Configuration.UI_MODE_TYPE_NORMAL;
    }

    float getContrast(int user) {
        return 0;
    }
}
