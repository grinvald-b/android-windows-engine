// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.Intent;
import android.os.BatteryManager;
import android.os.BatteryProperty;

/** What Windows says about the battery and the power, for three services of Android. */
final class Battery {
    /** percent: of the battery, or -1 if this computer has none.  saver: the battery saver of Windows is on. */
    private record State(int percent, boolean plugged, boolean charging, boolean saver) {}

    private static final long OFTEN = 20_000;
    private static State sLast;
    private static boolean sWatches;

    private static State now() {
        String[] words;
        try {
            words = Shell.ask("battery").split(" ");
        } catch (IllegalStateException e) {
            if (!(e.getCause() instanceof android.system.ErrnoException error) || error.errno != android.system.OsConstants.ENOENT) throw e;
            return new State(-1, true, false, false);  // there is no Windows (the engine's own tests on Linux)
        }
        return new State(Integer.parseInt(words[0]), words[1].equals("1"), words[2].equals("1"), words[3].equals("1"));
    }

    private static int status(State s) {
        // (A phone without a battery that works from the wall says that it is full.)
        if (s.percent < 0 || s.plugged && s.percent == 100) return BatteryManager.BATTERY_STATUS_FULL;
        return s.charging ? BatteryManager.BATTERY_STATUS_CHARGING
                : s.plugged ? BatteryManager.BATTERY_STATUS_NOT_CHARGING : BatteryManager.BATTERY_STATUS_DISCHARGING;
    }

    private static Intent intent(State s) {
        int level = s.percent < 0 ? 100 : s.percent;
        return new Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PRESENT, s.percent >= 0)
                .putExtra(BatteryManager.EXTRA_BATTERY_LOW, level <= 15 && !s.plugged)
                .putExtra(BatteryManager.EXTRA_STATUS, status(s))
                .putExtra(BatteryManager.EXTRA_PLUGGED, s.plugged ? BatteryManager.BATTERY_PLUGGED_AC : 0)
                .putExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD)
                .putExtra(BatteryManager.EXTRA_TECHNOLOGY, "Li-ion");
    }

    static Intent intent() {
        return intent(now());
    }

    /** Somebody wants to hear of it from now on. */
    static synchronized void watch() {
        if (sWatches) return;
        sWatches = true;
        sLast = now();
        Main.handler().postDelayed(Battery::look, OFTEN);
    }

    private static void look() {
        State s = now(), before = sLast;
        sLast = s;
        if (!s.equals(before)) {
            Broadcasts all = Broadcasts.sThis;
            all.tell(intent(s));
            if (s.plugged != before.plugged) {
                all.tell(new Intent(s.plugged ? Intent.ACTION_POWER_CONNECTED : Intent.ACTION_POWER_DISCONNECTED));
            }
            if (s.saver != before.saver) all.tell(new Intent("android.os.action.POWER_SAVE_MODE_CHANGED"));
            boolean low = s.percent >= 0 && s.percent <= 15, wasLow = before.percent >= 0 && before.percent <= 15;
            if (low != wasLow) all.tell(new Intent(low ? Intent.ACTION_BATTERY_LOW : Intent.ACTION_BATTERY_OKAY));
        }
        Main.handler().postDelayed(Battery::look, OFTEN);
    }

    /** IBatteryPropertiesRegistrar.  Other answers than 0: this phone does not know. */
    int getProperty(int id, BatteryProperty property) {
        State s = now();
        if (id == BatteryManager.BATTERY_PROPERTY_CAPACITY) property.setLong(s.percent < 0 ? 100 : s.percent);
        else if (id == BatteryManager.BATTERY_PROPERTY_STATUS) property.setLong(status(s));
        else return -1;
        return 0;
    }

    /** IBatteryStats. */
    boolean isCharging() {
        return now().plugged;
    }

    /** IPowerManager. */
    static boolean saves() {
        return now().saver;
    }
}
