// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * The colours of the phone go by its wallpaper, as on new phones.  What is kept is the colour of that
 * ("engine_wall": degrees on the circle of colours, "p" before them for a picture of the person, and "l" for an app that
 * draws it, whose name comes after a space: Walls.java).
 */
final class Tones {
    static final String KEPT = "engine_wall";
    /** The colour of the phone as it comes, whose tones are those of res/values/colors.xml. */
    static final int FIRST = 246;
    private static int sHue = FIRST;
    private static long sRead = -1;

    static String kept(Context c) {
        String kept = Settings.Global.getString(c.getContentResolver(), KEPT);
        return kept == null ? "" : kept;
    }

    static int hue(String kept) {
        try {
            return kept.isEmpty() ? FIRST : Math.floorMod(Integer.parseInt(kept.replaceFirst("^[pl]", "").replaceFirst(" .*", "")), 360);
        } catch (NumberFormatException e) {
            android.util.Log.w("home", "no colour: " + kept);
            return FIRST;
        }
    }

    /** The settings are read at most once a second: a screen asks for a hundred colours. */
    private static synchronized int hue(Context c) {
        long now = SystemClock.uptimeMillis();
        if (sRead < 0 || now - sRead > 1000) {
            sRead = now;
            sHue = hue(kept(c));
        }
        return sHue;
    }

    static synchronized void changed() {
        sRead = -1;
    }

    static boolean night(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int color(int hue, float full, float light) {
        float part = full * Math.min(light, 1 - light);
        float[] rgb = new float[3];
        int[] steps = {0, 8, 4};
        for (int i = 0; i < 3; i++) {
            float k = (steps[i] + hue / 30f) % 12;
            rgb[i] = light - part * Math.max(-1, Math.min(Math.min(k - 3, 9 - k), 1));
        }
        return Color.rgb(rgb[0], rgb[1], rgb[2]);
    }

    /** With this much light; yellow and green are bright by themselves and get less, until white can be read on them. */
    private static int strong(int hue) {
        float light = 0.48f;
        int color = color(hue, 0.62f, light);
        while (light > 0.1f && 1.05f / (Color.luminance(color) + 0.05f) < 5.2f) color = color(hue, 0.62f, light -= 0.02f);
        return color;
    }

    /** A colour of colors.xml, as the wallpaper wants it. */
    static int of(Context c, int id) {
        int hue = hue(c);
        if (hue == FIRST) return c.getColor(id);
        boolean night = night(c);
        if (id == R.color.accent) return night ? color(hue, 0.85f, 0.80f) : strong(hue);
        if (id == R.color.accent_soft) return night ? color(hue, 0.32f, 0.24f) : color(hue, 0.80f, 0.93f);
        if (id == R.color.on_accent) return night ? color(hue, 0.55f, 0.13f) : Color.WHITE;
        if (id == R.color.shade) return night ? color(hue, 0.22f, 0.06f) : color(hue, 0.42f, 0.94f);
        if (id == R.color.bg) return night ? color(hue, 0.16f, 0.08f) : color(hue, 0.40f, 0.972f);
        if (id == R.color.card) return night ? color(hue, 0.16f, 0.13f) : Color.WHITE;
        return c.getColor(id);
    }

    /** The same colour, as far around the circle as this wallpaper is from the first one. */
    static int turned(int color, int hue) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[0] = Math.floorMod(Math.round(hsv[0]) + hue - FIRST, 360);
        return Color.HSVToColor(Color.alpha(color), hsv);
    }

    private Tones() {}
}
