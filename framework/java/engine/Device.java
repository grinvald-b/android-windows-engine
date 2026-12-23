// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.IThermalStatusListener;

/** Facts about the device itself. */
final class Device {
    /** IThermalService: Windows looks after the heat. */
    static final class Thermal {
        boolean registerThermalStatusListener(IThermalStatusListener listener) {
            return true;
        }

        boolean unregisterThermalStatusListener(IThermalStatusListener listener) {
            return true;
        }
    }

    /** IPowerManager: an app that runs has the screen. */
    static final class Power {
        boolean isInteractive() {
            return true;
        }

        boolean isDisplayInteractive(int display) {
            return true;
        }

        boolean isWakeLockLevelSupported(int level) {
            return true;
        }

        boolean isWakeLockLevelSupportedWithDisplayId(int level, int display) {
            return true;
        }

        boolean isIgnoringBatteryOptimizations(String app) {
            return true;
        }
    }

    private Device() {}
}
